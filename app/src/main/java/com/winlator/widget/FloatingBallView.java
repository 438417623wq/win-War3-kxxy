/* SPDX-License-Identifier: AGPL-3.0-only
 * Adapted from Warsmash FloatingBallView 0.5.138-rts; see docs/floating-controls.md.
 */
package com.winlator.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * The floating ball on its own, with nothing else of the overlay attached: a dark disc that holds its own over snow and
 * ash, a ring that says what state the layer is in, a mark that names the scheme without asking the player to remember a
 * letter, and the two badges that hang off it — the mouse button a tap sends, and how many keys are still held.
 * <p>
 * Everything is drawn by hand rather than cut from a nine-patch, because the ball has to keep its shape at 52dp, on any
 * density, over any map, and because the mark changes with the scheme and the grip changes as it tucks.
 * <p>
 * This file is a standalone extract of {@code RtsOverlay.BallView} from Warsmash 0.5.138-rts. The drawing, the colours,
 * the sizes and the order of the layers are the same as in the overlay; what was lifted out of the host is the state it
 * used to read from its parent ({@code scheme}, {@code ballRing}, {@code ballTuck}, {@code ballX}, {@code latchedKeys},
 * {@code RtsOverlayState.rightButton()}), which here arrives through setters and is animated by the view itself.
 *
 * <h2>Layers, in drawing order</h2>
 *
 * <ol>
 * <li>soft shadow — a blurred circle a little below the disc, darker while the ball is held</li>
 * <li>disc — {@code #F21D2629}, almost opaque so the map shows only faintly through it</li>
 * <li>top light — a 140° arc along the upper edge, 24% white, which reads as a raised surface</li>
 * <li>state ring — teal when idle, amber when the panel is open or the layer is being edited; thicker while held</li>
 * <li>mark — mouse / fingertip / crossed swords / MOBA reticle, the one thing that says which scheme is running</li>
 * <li>grip — two short bars that replace the mark once the ball has tucked itself against the edge</li>
 * <li>mouse badge — RTS only, a small mouse drawn with the button a tap will send filled in</li>
 * <li>lock pill — how many keys are still held; the number only appears above one</li>
 * </ol>
 *
 * <h2>Usage</h2>
 *
 * <pre>
 * FloatingBallView ball = new FloatingBallView(context);
 * ball.setScheme(FloatingBallView.Scheme.RTS);
 * ball.setActive(true);              // panel open: the ring warms up and stays warm
 * ball.setRightButton(true);         // RTS: taps send the right mouse button
 * ball.setHeldKeys(2);               // two latched keys: the pill shows a lock and a 2
 * ball.setLeftSide(true);            // badges face inwards, away from the screen edge
 * ball.setTucked(true);              // collapse against the edge, grip lines fade in
 * </pre>
 *
 * The view has no touch handling of its own: in the overlay, dragging, snapping to the edge and the 3-second collapse
 * live in the host (see {@code original/ball-positioning-excerpt.java}). A drop-in host is 60 lines, so it is kept out
 * of here rather than guessed at.
 */
public final class FloatingBallView extends View {

	/** Which scheme the ball names in its middle. */
	public enum Scheme {
		/** Native mouse and keyboard: a mouse, no badge. */
		MOUSE,
		/** Native touch: a fingertip with its ripple. */
		TOUCH,
		/** RTS touch layer: crossed swords, plus the mouse badge. */
		RTS,
		/** MOBA-style controls: a reticle. */
		MOBA
	}

	/** Idle ring: the layer is there and waiting. */
	public static final int ACCENT = 0xFF2FD8CB;
	/** Warm ring: the panel is open, or the layout is being edited. */
	public static final int WARN = 0xFFFF9E5E;
	/** The mark, the grip and the badge numbers. */
	public static final int TEXT = 0xFFE8F1F2;
	/** The disc itself, at 95% opacity. */
	public static final int DISC = 0xF21D2629;
	/** The well behind the mouse badge, opaque so the badge reads over the ring. */
	public static final int WELL = 0xFF10191C;

	/** Diameter of the disc. The view is wider than this by {@link #MARGIN_DP} on each side, for the shadow. */
	public static final float BALL_DP = 52;
	/** Room for the shadow, which is drawn inside the view rather than cast by the window. */
	public static final float MARGIN_DP = 6;
	/** How long the ring takes to travel to the colour of the new state, and the tuck to travel to its place. */
	public static final long BALL_MOVE_MS = 160;

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final BlurMaskFilter blur;
	private final RectF oval = new RectF();

	private Scheme scheme = Scheme.TOUCH;
	/** Panel open or editing: the ring goes warm. */
	private boolean active;
	/** The ball sits in the left half of the screen, so badges go on its right, and the other way round. */
	private boolean leftSide = true;
	/** RTS only: whether the next tap sends the right mouse button. */
	private boolean rightButton;
	/** Keys still held down by the layer; nothing is drawn while it is zero. */
	private int heldKeys;
	/** 0 standing out, 1 tucked against the edge. It travels between the two. */
	private float tuck;
	private ValueAnimator tuckAnimator;
	/** The ring's colour as drawn, which moves towards the colour of the state rather than snapping to it. */
	private int ring = ACCENT;
	private ValueAnimator ringAnimator;

	public FloatingBallView(final Context context) {
		super(context);
		this.blur = new BlurMaskFilter(px(4.5f), BlurMaskFilter.Blur.NORMAL);
		init();
	}

	public FloatingBallView(final Context context, final AttributeSet attrs) {
		super(context, attrs);
		this.blur = new BlurMaskFilter(px(4.5f), BlurMaskFilter.Blur.NORMAL);
		init();
	}

	public FloatingBallView(final Context context, final AttributeSet attrs, final int defStyleAttr) {
		super(context, attrs, defStyleAttr);
		this.blur = new BlurMaskFilter(px(4.5f), BlurMaskFilter.Blur.NORMAL);
		init();
	}

	private void init() {
		setClickable(true);
		// A blurred shadow only comes out of a software canvas.
		setLayerType(LAYER_TYPE_SOFTWARE, null);
	}

	@Override
	protected void onDetachedFromWindow() {
		if (this.ringAnimator != null) this.ringAnimator.cancel();
		if (this.tuckAnimator != null) this.tuckAnimator.cancel();
		super.onDetachedFromWindow();
	}

	// ------------------------------------------------------------------ state

	public Scheme getScheme() {
		return this.scheme;
	}

	public void setScheme(final Scheme scheme) {
		if (this.scheme == scheme) {
			return;
		}
		this.scheme = scheme;
		invalidate();
	}

	public boolean isActive() {
		return this.active;
	}

	/** Warms the ring for an open panel or an edit, and cools it back when the layer returns to resting. */
	public void setActive(final boolean active) {
		if (this.active == active) {
			return;
		}
		this.active = active;
		final int target = active ? WARN : ACCENT;
		if (this.ringAnimator != null) {
			this.ringAnimator.cancel();
		}
		final ValueAnimator animator = ValueAnimator.ofArgb(this.ring, target);
		animator.setDuration(BALL_MOVE_MS);
		animator.addUpdateListener(animation -> {
			this.ring = (int) animation.getAnimatedValue();
			invalidate();
		});
		this.ringAnimator = animator;
		animator.start();
	}

	public boolean isTucked() {
		return this.tuck >= 1f;
	}

	/** Tucks the ball against the edge, where the mark gives way to two grip bars, or brings it back out. */
	public void setTucked(final boolean tucked) {
		setTucked(tucked, false);
	}

	/**
	 * @param atOnce land there in this frame, which is what a grab needs: a ball still sliding out from under the
	 *            finger would start the drag from the wrong place
	 */
	public void setTucked(final boolean tucked, final boolean atOnce) {
		if (this.tuckAnimator != null) {
			this.tuckAnimator.cancel();
			this.tuckAnimator = null;
		}
		final float target = tucked ? 1f : 0f;
		if (atOnce || (target == this.tuck)) {
			this.tuck = target;
			invalidate();
			return;
		}
		final ValueAnimator animator = ValueAnimator.ofFloat(this.tuck, target);
		animator.setDuration(BALL_MOVE_MS);
		animator.addUpdateListener(animation -> {
			this.tuck = (float) animation.getAnimatedValue();
			invalidate();
		});
		this.tuckAnimator = animator;
		animator.start();
	}

	/** Which half of the screen the ball rests in; the badges hang on the side that faces into it. */
	public void setLeftSide(final boolean leftSide) {
		if (this.leftSide == leftSide) {
			return;
		}
		this.leftSide = leftSide;
		invalidate();
	}

	/** RTS only: whether a tap sends the right mouse button, which fills the right half of the badge. */
	public void setRightButton(final boolean rightButton) {
		if (this.rightButton == rightButton) {
			return;
		}
		this.rightButton = rightButton;
		invalidate();
	}

	/** Keys the layer is still holding, so a locked Shift is never a mystery. Zero draws nothing. */
	public void setHeldKeys(final int heldKeys) {
		final int wanted = Math.max(0, heldKeys);
		if (this.heldKeys == wanted) {
			return;
		}
		this.heldKeys = wanted;
		invalidate();
	}

	// ----------------------------------------------------------------- layout

	@Override
	protected void onMeasure(final int widthMeasureSpec, final int heightMeasureSpec) {
		final int side = Math.round(px(BALL_DP + (MARGIN_DP * 2)));
		setMeasuredDimension(resolveSize(side, widthMeasureSpec), resolveSize(side, heightMeasureSpec));
	}

	private float px(final float dp) {
		return dp * getResources().getDisplayMetrics().density;
	}

	// ---------------------------------------------------------------- drawing

	@Override
	protected void onDraw(final Canvas canvas) {
		final float cx = getWidth() / 2f;
		final float cy = getHeight() / 2f;
		final float radius = (px(BALL_DP) / 2f) - px(1.5f);
		final boolean held = isPressed();
		// Badges go on the side of the ball that faces into the screen, where they are not cut off by the edge.
		final float inward = this.leftSide ? 1f : -1f;

		this.shadow.setMaskFilter(this.blur);
		this.shadow.setColor(held ? 0x99000000 : 0x5C000000);
		canvas.drawCircle(cx, cy + (radius * 0.12f), radius * 0.95f, this.shadow);
		this.shadow.setMaskFilter(null);

		this.paint.setStyle(Paint.Style.FILL);
		this.paint.setColor(DISC);
		canvas.drawCircle(cx, cy, radius, this.paint);

		this.paint.setStyle(Paint.Style.STROKE);
		this.paint.setStrokeCap(Paint.Cap.ROUND);
		// A thin light along the top edge, so the disc reads as raised rather than as a flat dot of colour.
		this.paint.setStrokeWidth(Math.max(1f, px(1)));
		this.paint.setColor(0x3DFFFFFF);
		final float light = radius - px(0.7f);
		this.oval.set(cx - light, cy - light, cx + light, cy + light);
		canvas.drawArc(this.oval, 200, 140, false, this.paint);

		final float stroke = radius * (held ? 0.17f : 0.085f);
		this.paint.setStrokeWidth(stroke);
		this.paint.setColor(this.ring);
		canvas.drawCircle(cx, cy, radius - (stroke / 2f) - px(0.75f), this.paint);

		// The mark and the bars cross over as the ball tucks. The alpha travels in the colour rather than on the
		// paint, because the icon drawing sets the colour itself and would put the alpha straight back.
		glyph(canvas, markName(), cx, cy, radius * 1.05f, withAlpha(TEXT, 1f - this.tuck));
		if (this.tuck > 0f) {
			// Tucked, the mark is mostly off the edge: two short bars stand in its place and say "pull me".
			final float grip = cx + (inward * radius * 0.42f);
			this.paint.setStrokeWidth(Math.max(2f, px(2)));
			this.paint.setColor(withAlpha(TEXT, this.tuck));
			for (int i = -1; i <= 1; i += 2) {
				final float x = grip + (i * radius * 0.17f);
				canvas.drawLine(x, cy - (radius * 0.42f), x, cy + (radius * 0.42f), this.paint);
			}
		}

		if (this.scheme == Scheme.RTS) {
			// Which mouse button a tap sends: the mouse is drawn with that button filled in, so the badge says what it
			// means without a colour having to be learned.
			final float bx = cx + (inward * radius * 0.72f);
			final float by = cy - (radius * 0.72f);
			final float br = radius * 0.28f;
			final int color = this.rightButton ? WARN : ACCENT;
			this.paint.setStyle(Paint.Style.FILL);
			this.paint.setColor(WELL);
			canvas.drawCircle(bx, by, br, this.paint);
			this.paint.setStyle(Paint.Style.STROKE);
			this.paint.setStrokeWidth(Math.max(1f, px(1)));
			this.paint.setColor(color);
			canvas.drawCircle(bx, by, br - (this.paint.getStrokeWidth() / 2f), this.paint);
			icon(canvas, this.rightButton ? "mouseRight" : "mouseLeft", bx, by, br * 1.3f, color);
		}

		if (this.heldKeys > 0) {
			// A key is still held: say so even with the panel closed, so a locked Shift is never a mystery.
			final float height = radius * 0.5f;
			final String count = String.valueOf(this.heldKeys);
			final float width = (height * 1.3f)
					+ ((this.heldKeys > 1) ? (count.length() * height * 0.6f) : 0f);
			final float anchor = cx + (inward * radius * 0.98f);
			final float left = (inward > 0) ? (anchor - width) : anchor;
			final float top = cy + (radius * 0.44f);
			this.oval.set(left, top, left + width, top + height);
			this.paint.setStyle(Paint.Style.FILL);
			this.paint.setColor(WARN);
			canvas.drawRoundRect(this.oval, height / 2f, height / 2f, this.paint);
			glyph(canvas, "lock", left + (height * 0.62f), top + (height / 2f), height * 0.62f, WELL);
			if (this.heldKeys > 1) {
				this.paint.setStyle(Paint.Style.FILL);
				this.paint.setTextAlign(Paint.Align.CENTER);
				this.paint.setTypeface(Typeface.DEFAULT_BOLD);
				this.paint.setTextSize(height * 0.62f);
				this.paint.setColor(WELL);
				final float textX = left + (height * 1.3f) + ((width - (height * 1.3f)) / 2f);
				canvas.drawText(count, textX,
						top + (height / 2f) - ((this.paint.descent() + this.paint.ascent()) / 2f), this.paint);
				this.paint.setTypeface(Typeface.DEFAULT);
			}
		}
	}

	/** The mark in the middle, which names the scheme running. */
	private String markName() {
		switch (this.scheme) {
		case MOBA:
			return "moba";
		case RTS:
			return "swords";
		case TOUCH:
			return "tap";
		default:
			return "mouse";
		}
	}

	/** The same colour at another opacity, on a scale from clear to solid. */
	private static int withAlpha(final int color, final float alpha) {
		return (color & 0x00FFFFFF) | (Math.round(Math.max(0f, Math.min(1f, alpha)) * 255) << 24);
	}

	// ------------------------------------------------------------------ icons

	/*
	 * The five marks and two mouse pictures the ball uses, lifted out of RtsIcons so this file stands alone. They are
	 * drawn in the same 24 by 24 box as the rest of that icon set, stroked at the same width, so the ball looks the same
	 * whether it uses these or the shared set.
	 */

	/** The editor's line icons: the mark in the middle of the ball, and the padlock on the pill. */
	private void glyph(final Canvas canvas, final String name, final float cx, final float cy, final float size,
			final int color) {
		final int restore = canvas.save();
		canvas.translate(cx - (size / 2f), cy - (size / 2f));
		canvas.scale(size / 24f, size / 24f);
		this.paint.setStyle(Paint.Style.STROKE);
		this.paint.setStrokeCap(Paint.Cap.ROUND);
		this.paint.setStrokeJoin(Paint.Join.ROUND);
		this.paint.setStrokeWidth(2f);
		this.paint.setColor(color);
		final Path path = new Path();
		switch (name) {
		case "moba":
			canvas.drawCircle(12, 12, 6.5f, this.paint);
			canvas.drawCircle(12, 12, 2.5f, this.paint);
			canvas.drawLine(12, 2, 12, 6, this.paint);
			canvas.drawLine(12, 18, 12, 22, this.paint);
			canvas.drawLine(2, 12, 6, 12, this.paint);
			canvas.drawLine(18, 12, 22, 12, this.paint);
			break;
		case "swords":
			// Two blades crossing, each ending in a cross-guard: the mark of the RTS scheme.
			path.moveTo(5, 5);
			path.lineTo(19, 19);
			path.moveTo(19, 5);
			path.lineTo(5, 19);
			canvas.drawPath(path, this.paint);
			path.reset();
			path.moveTo(14.5f, 20);
			path.lineTo(20, 14.5f);
			path.moveTo(4, 14.5f);
			path.lineTo(9.5f, 20);
			canvas.drawPath(path, this.paint);
			break;
		case "tap":
			// A fingertip with the ripple it makes, for the touch scheme.
			path.addRoundRect(new RectF(9.5f, 9, 14.5f, 21), 2.5f, 2.5f, Path.Direction.CW);
			path.addCircle(12, 8.5f, 2.5f, Path.Direction.CW);
			canvas.drawPath(path, this.paint);
			path.reset();
			path.addArc(new RectF(4.5f, 2.5f, 19.5f, 17.5f), 200, 50);
			path.addArc(new RectF(4.5f, 2.5f, 19.5f, 17.5f), 290, 50);
			canvas.drawPath(path, this.paint);
			break;
		case "lock":
			// The body is closed so it stays solid at the size of a badge; the shackle is an open arc above it.
			path.addRoundRect(new RectF(6, 11, 18, 20), 2, 2, Path.Direction.CW);
			canvas.drawPath(path, this.paint);
			path.reset();
			path.addArc(new RectF(8.5f, 4, 15.5f, 14), 180, 180);
			canvas.drawPath(path, this.paint);
			break;
		case "mouse":
		default:
			mouse(canvas, false, false);
			break;
		}
		canvas.restoreToCount(restore);
		this.paint.setStyle(Paint.Style.FILL);
	}

	/** The key pictures the badge uses: a mouse, filled on the side whose button a tap sends. */
	private void icon(final Canvas canvas, final String name, final float cx, final float cy, final float size,
			final int color) {
		final int restore = canvas.save();
		canvas.translate(cx - (size / 2f), cy - (size / 2f));
		canvas.scale(size / 24f, size / 24f);
		this.paint.setStyle(Paint.Style.STROKE);
		this.paint.setStrokeCap(Paint.Cap.ROUND);
		this.paint.setStrokeJoin(Paint.Join.ROUND);
		this.paint.setStrokeWidth(2.1f);
		this.paint.setColor(color);
		mouse(canvas, "mouseLeft".equals(name), "mouseRight".equals(name));
		canvas.restoreToCount(restore);
		this.paint.setStyle(Paint.Style.FILL);
	}

	private void mouse(final Canvas canvas, final boolean left, final boolean right) {
		// Wide enough to read at the size a small key gives it: a narrow body turned into an unreadable pill.
		final RectF body = new RectF(5, 3, 19, 21);
		final Path outline = new Path();
		outline.addRoundRect(body, 5f, 5f, Path.Direction.CW);
		canvas.drawPath(outline, this.paint);
		if (left || right) {
			final Path fill = new Path();
			if (left) {
				fill.addRect(5, 3, 12, 11, Path.Direction.CW);
			}
			else {
				fill.addRect(12, 3, 19, 11, Path.Direction.CW);
			}
			final Paint.Style style = this.paint.getStyle();
			this.paint.setStyle(Paint.Style.FILL);
			final int restore = canvas.save();
			canvas.clipPath(outline);
			canvas.drawPath(fill, this.paint);
			canvas.restoreToCount(restore);
			this.paint.setStyle(style);
		}
		else {
			final Path middle = new Path();
			middle.addRect(11, 6, 13, 12, Path.Direction.CW);
			final Paint.Style style = this.paint.getStyle();
			this.paint.setStyle(Paint.Style.FILL);
			canvas.drawPath(middle, this.paint);
			this.paint.setStyle(style);
		}
	}
}
