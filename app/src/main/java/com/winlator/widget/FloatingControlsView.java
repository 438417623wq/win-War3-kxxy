package com.winlator.widget;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.winlator.R;
import com.winlator.inputcontrols.FloatingControlsInput;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.XKeycode;
import com.winlator.xserver.XServer;

import java.util.ArrayList;
import java.util.EnumMap;

/** In-activity controls that route touches outside the panel to the game's input layer. */
public final class FloatingControlsView extends FrameLayout {
    public interface Host {
        void showKeyboard();
        void showInputControls();
        void showMenu();
    }

    private static final long TUCK_DELAY_MS = 3000;
    private static final long MIN_PRESS_MS = 80;
    private final SharedPreferences settings;
    private final TouchpadView touchpad;
    private final View inputControls;
    private final Host host;
    private final FloatingControlsInput input;
    private final FloatingBallView ball;
    private final ScrollView panel;
    private final TextView cursorMode;
    private final ArrayList<PressBinding> bindings = new ArrayList<>();
    private final EnumMap<XKeycode, TextView> modifierViews = new EnumMap<>(XKeycode.class);
    private final Runnable tuckTask = () -> setTucked(true);
    private boolean leftSide;
    private float verticalPosition;
    private boolean tucked;
    private boolean dragging;
    private boolean suspended = true;
    private boolean hostActive;
    private float downX, downY, startX, startY;
    private int controlPointerIds;
    private int gamePointerIds;
    private View gameTouchTarget;
    private MotionEvent lastGameTouch;

    public FloatingControlsView(Context context, XServer xServer, TouchpadView touchpad, View inputControls, Host host) {
        super(context);
        this.touchpad = touchpad;
        this.inputControls = inputControls;
        this.host = host;
        settings = context.getSharedPreferences("floating_controls", Context.MODE_PRIVATE);
        leftSide = settings.getBoolean("left_side", false);
        verticalPosition = Math.max(0, Math.min(1, settings.getFloat("vertical_position", 0.35f)));
        input = new FloatingControlsInput(new FloatingControlsInput.Sink() {
            @Override public void key(XKeycode key, boolean pressed) {
                if (pressed) xServer.injectKeyPress(key);
                else xServer.injectKeyRelease(key);
            }
            @Override public void button(Pointer.Button button, boolean pressed) {
                if (pressed) xServer.injectPointerButtonPress(button);
                else xServer.injectPointerButtonRelease(button);
            }
        });
        setMotionEventSplittingEnabled(true);
        setClipChildren(true);
        setFocusable(false);
        setLayoutParams(new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        ball = new FloatingBallView(context);
        ball.setScheme(FloatingBallView.Scheme.RTS);
        ball.setContentDescription(getResources().getString(R.string.floating_controls));
        ball.setOnClickListener(v -> togglePanel());
        ball.setOnTouchListener((v, event) -> handleBallTouch(event));
        addView(ball, new FrameLayout.LayoutParams(dp(64), dp(64)));

        panel = new ScrollView(context);
        panel.setVisibility(GONE);
        panel.setFillViewport(false);
        panel.setBackground(background(FloatingBallView.DISC, FloatingBallView.ACCENT));
        panel.setElevation(dp(8));
        panel.setClickable(true);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(8), dp(8), dp(8), dp(8));
        panel.addView(content);
        addView(panel);

        LinearLayout title = row(content);
        TextView heading = button(getResources().getString(R.string.floating_controls));
        heading.setTextColor(FloatingBallView.ACCENT);
        addCell(title, heading, 3);
        addAction(title, getResources().getString(R.string.floating_close), this::closePanel);
        TextView hint = new TextView(context);
        hint.setText(R.string.floating_controls_hint);
        hint.setTextColor(0xFF8FA3A8);
        hint.setTextSize(11);
        hint.setPadding(dp(4), dp(4), dp(4), dp(6));
        content.addView(hint);

        cursorMode = button("");
        addCell(row(content), cursorMode, 1);
        cursorMode.setOnClickListener(v -> {
            touchpad.setMoveCursorToTouchpoint(!touchpad.isMoveCursorToTouchpoint());
            syncState();
        });
        LinearLayout mouse = row(content);
        addPress(mouse, getResources().getString(R.string.floating_left_mouse), null, Pointer.Button.BUTTON_LEFT);
        addPress(mouse, getResources().getString(R.string.floating_right_mouse), null, Pointer.Button.BUTTON_RIGHT);
        addPress(mouse, "↑", null, Pointer.Button.BUTTON_SCROLL_UP);
        addPress(mouse, "↓", null, Pointer.Button.BUTTON_SCROLL_DOWN);

        LinearLayout modifiers = row(content);
        addModifier(modifiers, "Shift", XKeycode.KEY_SHIFT_L);
        addModifier(modifiers, "Ctrl", XKeycode.KEY_CTRL_L);
        addModifier(modifiers, "Alt", XKeycode.KEY_ALT_L);
        addAction(modifiers, getResources().getString(R.string.floating_release), this::releaseAll);
        addKeys(content, new String[]{"F1", "F2", "F3", "Tab", "Esc"},
                new XKeycode[]{XKeycode.KEY_F1, XKeycode.KEY_F2, XKeycode.KEY_F3, XKeycode.KEY_TAB, XKeycode.KEY_ESC});
        addKeys(content, new String[]{"1", "2", "3", "4", "5", "6"},
                new XKeycode[]{XKeycode.KEY_1, XKeycode.KEY_2, XKeycode.KEY_3, XKeycode.KEY_4, XKeycode.KEY_5, XKeycode.KEY_6});
        addKeys(content, new String[]{"Q", "W", "E", "R", "A", "S"},
                new XKeycode[]{XKeycode.KEY_Q, XKeycode.KEY_W, XKeycode.KEY_E, XKeycode.KEY_R, XKeycode.KEY_A, XKeycode.KEY_S});
        addKeys(content, new String[]{"D", "F", "B", "H", "Space", "Enter"},
                new XKeycode[]{XKeycode.KEY_D, XKeycode.KEY_F, XKeycode.KEY_B, XKeycode.KEY_H, XKeycode.KEY_SPACE, XKeycode.KEY_ENTER});
        addKeys(content, new String[]{"←", "↑", "↓", "→"},
                new XKeycode[]{XKeycode.KEY_LEFT, XKeycode.KEY_UP, XKeycode.KEY_DOWN, XKeycode.KEY_RIGHT});
        LinearLayout actions = row(content);
        addAction(actions, getResources().getString(R.string.keyboard), () -> runHost(host::showKeyboard));
        addAction(actions, getResources().getString(R.string.input_controls), () -> runHost(host::showInputControls));
        addAction(actions, getResources().getString(R.string.floating_menu), () -> runHost(host::showMenu));
        syncState();
        setVisibility(settings.getBoolean("enabled", true) ? VISIBLE : GONE);
    }

    private void runHost(Runnable action) {
        closePanel();
        releaseAll();
        action.run();
    }

    private void togglePanel() {
        if (suspended) return;
        setTucked(false);
        if (!closePanel()) {
            syncState();
            panel.setVisibility(VISIBLE);
            ball.setActive(true);
            positionPanel();
        }
    }

    private void addKeys(LinearLayout parent, String[] labels, XKeycode[] keys) {
        LinearLayout row = row(parent);
        for (int i = 0; i < keys.length; i++) addPress(row, labels[i], keys[i], null);
    }

    private void addPress(LinearLayout row, String label, XKeycode key, Pointer.Button mouse) {
        TextView view = button(label);
        addCell(row, view, 1);
        PressBinding binding = new PressBinding(view, key, mouse);
        bindings.add(binding);
        view.setOnTouchListener((v, event) -> binding.onTouch(event));
    }

    private void addModifier(LinearLayout row, String label, XKeycode key) {
        TextView view = button(label);
        view.setContentDescription(getResources().getString(R.string.floating_lock_modifier, label));
        addCell(row, view, 1);
        modifierViews.put(key, view);
        view.setOnClickListener(v -> {
            input.toggleLatch(key);
            syncState();
        });
    }

    private void addAction(LinearLayout row, String label, Runnable action) {
        TextView view = button(label);
        addCell(row, view, 1);
        view.setOnClickListener(v -> action.run());
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        parent.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void addCell(LinearLayout row, View view, float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), weight);
        params.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(view, params);
    }

    private TextView button(String label) {
        TextView view = new TextView(getContext());
        view.setText(label);
        view.setTextSize(12);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setTextColor(FloatingBallView.TEXT);
        view.setGravity(Gravity.CENTER);
        view.setBackground(background(0xFF192327, 0x334B656A));
        view.setClickable(true);
        view.setFocusable(false);
        return view;
    }

    private GradientDrawable background(int color, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(10));
        drawable.setStroke(dp(1), border);
        return drawable;
    }

    public void syncState() {
        cursorMode.setText(touchpad.isMoveCursorToTouchpoint()
                ? R.string.floating_cursor_direct : R.string.floating_cursor_relative);
        for (XKeycode key : modifierViews.keySet()) {
            TextView view = modifierViews.get(key);
            view.setSelected(input.isLatched(key));
            view.setTextColor(input.isLatched(key) ? FloatingBallView.WARN : FloatingBallView.TEXT);
        }
        ball.setHeldKeys(input.getLatchCount());
        ball.setRightButton(input.isButtonPressed(Pointer.Button.BUTTON_RIGHT));
        touchpad.setPointerButtonPressSuppressed(input.isButtonPressed(Pointer.Button.BUTTON_LEFT)
                || input.isButtonPressed(Pointer.Button.BUTTON_RIGHT));
    }

    public boolean closePanel() {
        if (panel.getVisibility() != VISIBLE) return false;
        // A second finger or Back can close the panel while a button is still held.
        // Keep explicit modifier locks, but cancel momentary presses and their timers.
        for (PressBinding binding : bindings) binding.cancel();
        panel.setVisibility(GONE);
        ball.setActive(false);
        scheduleTuck();
        return true;
    }

    public void releaseAll() {
        for (PressBinding binding : bindings) binding.cancel();
        input.releaseAll();
        syncState();
    }

    public void suspend() {
        suspended = true;
        cancelGameTouch();
        controlPointerIds = 0;
        removeCallbacks(tuckTask);
        dragging = false;
        ball.animate().cancel();
        ball.setPressed(false);
        ball.setScaleX(1);
        ball.setScaleY(1);
        releaseAll();
        closePanel();
    }

    private void resume() {
        suspended = false;
        syncState();
        positionBall();
        scheduleTuck();
    }

    public void setHostActive(boolean active) {
        hostActive = active;
        if (active && getVisibility() == VISIBLE) resume();
        else suspend();
    }

    public void setControlsVisible(boolean visible) {
        if (!visible) suspend();
        setVisibility(visible ? VISIBLE : GONE);
        settings.edit().putBoolean("enabled", visible).apply();
        if (visible && hostActive) resume();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (suspended) return false;
        int action = event.getActionMasked();
        int pointerId = event.getPointerId(event.getActionIndex());
        if (action == MotionEvent.ACTION_DOWN) {
            cancelGameTouch();
            controlPointerIds = 0;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            float x = event.getX(event.getActionIndex());
            float y = event.getY(event.getActionIndex());
            if (containsTouch(ball, x, y) || containsTouch(panel, x, y)) {
                controlPointerIds |= 1 << pointerId;
            } else {
                gamePointerIds |= 1 << pointerId;
                if (gameTouchTarget == null) {
                    gameTouchTarget = inputControls.getVisibility() == VISIBLE ? inputControls : touchpad;
                }
            }
        }
        // Route both streams explicitly. Android otherwise assigns a new finger outside
        // the panel to the panel's existing touch target once it owns the gesture.
        MotionEvent controls = selectPointers(event, controlPointerIds);
        if (controls != null) {
            super.dispatchTouchEvent(controls);
            controls.recycle();
        }
        MotionEvent game = selectPointers(event, gamePointerIds);
        if (game != null) {
            int[] sourceLocation = new int[2];
            int[] targetLocation = new int[2];
            getLocationOnScreen(sourceLocation);
            gameTouchTarget.getLocationOnScreen(targetLocation);
            game.offsetLocation(sourceLocation[0] - targetLocation[0], sourceLocation[1] - targetLocation[1]);
            gameTouchTarget.dispatchTouchEvent(game);
            if (lastGameTouch != null) lastGameTouch.recycle();
            lastGameTouch = MotionEvent.obtain(game);
            game.recycle();
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            controlPointerIds &= ~(1 << pointerId);
            gamePointerIds &= ~(1 << pointerId);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            controlPointerIds = 0;
            gamePointerIds = 0;
        }
        if (gamePointerIds == 0) clearGameTouch();
        return true;
    }

    private boolean containsTouch(View view, float x, float y) {
        return view.getVisibility() == VISIBLE && x >= view.getX() && y >= view.getY()
                && x < view.getX() + view.getWidth() && y < view.getY() + view.getHeight();
    }

    private MotionEvent selectPointers(MotionEvent event, int pointerIds) {
        int count = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if ((pointerIds & (1 << event.getPointerId(i))) != 0) count++;
        }
        if (count == 0) return null;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[count];
        int actionIndex = -1;
        int index = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if ((pointerIds & (1 << event.getPointerId(i))) == 0) continue;
            properties[index] = new MotionEvent.PointerProperties();
            coordinates[index] = new MotionEvent.PointerCoords();
            event.getPointerProperties(i, properties[index]);
            event.getPointerCoords(i, coordinates[index]);
            if (i == event.getActionIndex()) actionIndex = index;
            index++;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            if (actionIndex < 0) action = MotionEvent.ACTION_MOVE;
            else if (count == 1) action = action == MotionEvent.ACTION_POINTER_DOWN
                    ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP;
            else action |= actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        }
        return MotionEvent.obtain(event.getDownTime(), event.getEventTime(), action, count, properties, coordinates,
                event.getMetaState(), event.getButtonState(), event.getXPrecision(), event.getYPrecision(),
                event.getDeviceId(), event.getEdgeFlags(), event.getSource(), event.getFlags());
    }

    private void cancelGameTouch() {
        if (lastGameTouch != null) {
            lastGameTouch.setAction(MotionEvent.ACTION_CANCEL);
            gameTouchTarget.dispatchTouchEvent(lastGameTouch);
        }
        gamePointerIds = 0;
        clearGameTouch();
    }

    private void clearGameTouch() {
        if (lastGameTouch != null) lastGameTouch.recycle();
        lastGameTouch = null;
        gameTouchTarget = null;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        post(() -> {
            positionBall();
            positionPanel();
            scheduleTuck();
        });
    }

    @Override protected void onDetachedFromWindow() {
        suspend();
        super.onDetachedFromWindow();
    }

    private boolean handleBallTouch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                removeCallbacks(tuckTask);
                ball.animate().cancel();
                downX = event.getRawX();
                downY = event.getRawY();
                setTucked(false);
                startX = ball.getX();
                startY = ball.getY();
                dragging = false;
                ball.setPressed(true);
                ball.setScaleX(0.92f);
                ball.setScaleY(0.92f);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (!dragging && dx * dx + dy * dy > slop * slop) {
                    dragging = true;
                    closePanel();
                    removeCallbacks(tuckTask);
                }
                if (dragging) {
                    ball.setScaleX(1.08f);
                    ball.setScaleY(1.08f);
                    ball.setX(clamp(startX + dx, 0, getWidth() - dp(64)));
                    ball.setY(clamp(startY + dy, 0, getHeight() - dp(64)));
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                ball.setPressed(false);
                ball.setScaleX(1);
                ball.setScaleY(1);
                if (dragging) {
                    leftSide = ball.getX() + dp(32) < getWidth() / 2f;
                    verticalPosition = clamp(ball.getY() / Math.max(1f, getHeight() - dp(64)), 0, 1);
                    settings.edit().putBoolean("left_side", leftSide)
                            .putFloat("vertical_position", verticalPosition).apply();
                    positionBall();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) ball.performClick();
                dragging = false;
                scheduleTuck();
                return true;
            default:
                return true;
        }
    }

    private void positionBall() {
        if (getWidth() == 0 || dragging) return;
        float side = dp(64);
        float x = leftSide ? 0 : Math.max(0, getWidth() - side);
        if (tucked) x += leftSide ? -dp(24) : dp(24);
        ball.setX(x);
        ball.setY(Math.max(0, getHeight() - side) * verticalPosition);
        ball.setLeftSide(leftSide);
    }

    private void positionPanel() {
        if (getWidth() == 0) return;
        int width = Math.min(dp(344), Math.max(1, getWidth() - dp(80)));
        int height = Math.min(dp(520), Math.max(1, getHeight() - dp(16)));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = leftSide ? dp(68) : Math.max(dp(8), getWidth() - dp(68) - width);
        params.topMargin = (getHeight() - height) / 2;
        panel.setLayoutParams(params);
    }

    private void setTucked(boolean value) {
        if (value && (panel.getVisibility() == VISIBLE || dragging || suspended)) return;
        tucked = value;
        ball.setTucked(value);
        positionBall();
        ball.setAlpha(value ? 0.85f : 1f);
    }

    private void scheduleTuck() {
        removeCallbacks(tuckTask);
        if (!suspended && getVisibility() == VISIBLE && panel.getVisibility() != VISIBLE && !dragging) {
            postDelayed(tuckTask, TUCK_DELAY_MS);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(Math.max(min, max), value));
    }

    private final class PressBinding {
        final TextView view;
        final XKeycode key;
        final Pointer.Button mouse;
        final Runnable release = this::release;
        boolean pressed;
        long pressedAt;

        PressBinding(TextView view, XKeycode key, Pointer.Button mouse) {
            this.view = view;
            this.key = key;
            this.mouse = mouse;
        }

        boolean onTouch(MotionEvent event) {
            if (suspended || panel.getVisibility() != VISIBLE) {
                cancel();
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancel();
                    pressed = true;
                    pressedAt = SystemClock.uptimeMillis();
                    view.setTextColor(FloatingBallView.ACCENT);
                    if (mouse == Pointer.Button.BUTTON_LEFT || mouse == Pointer.Button.BUTTON_RIGHT) {
                        // End the touchpad's previous click before the panel takes ownership.
                        touchpad.setPointerButtonPressSuppressed(true);
                    }
                    if (key != null) input.pressKey(key);
                    else input.pressButton(mouse);
                    syncState();
                    break;
                case MotionEvent.ACTION_UP:
                    if (pressed) postDelayed(release, Math.max(0, MIN_PRESS_MS - (SystemClock.uptimeMillis() - pressedAt)));
                    view.performClick();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancel();
                    break;
            }
            return true;
        }

        void cancel() {
            removeCallbacks(release);
            release();
        }

        void release() {
            if (!pressed) return;
            pressed = false;
            if (key != null) input.releaseKey(key);
            else input.releaseButton(mouse);
            view.setTextColor(FloatingBallView.TEXT);
            syncState();
        }
    }
}
