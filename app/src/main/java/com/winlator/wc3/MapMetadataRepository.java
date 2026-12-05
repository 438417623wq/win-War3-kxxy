package com.winlator.wc3;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Read-only metadata loader. Own one per screen and close it when the screen is destroyed. */
public final class MapMetadataRepository implements Closeable {
    private static final int MAX_CACHE_ENTRIES = 12;
    private static final long MAX_CACHE_BYTES = 16L * 1024 * 1024;
    private static final int MAX_PENDING_FILES = 64;
    private static final int MAX_WAITERS_PER_FILE = 32;

    public interface Callback {
        void onLoaded(Result result);
    }

    public static final class Result {
        public final MapMetadata metadata;
        public final Bitmap preview;
        /** Null on success; a readable metadata result may carry an optional-WTS warning. */
        public final String error;

        public Result(MapMetadata metadata, Bitmap preview, String error) {
            this.metadata = metadata;
            this.preview = preview;
            this.error = error;
        }
    }

    // Injection points keep cache/concurrency tests independent of Android's mockable stubs.
    interface Dispatcher {
        void post(Runnable action);
        void clear();
    }

    interface Loader {
        Result read(File file) throws IOException;
    }

    private final Object lock = new Object();
    private final ExecutorService worker;
    private final Dispatcher dispatcher;
    private final Loader loader;
    private final LinkedHashMap<Key, CacheEntry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Key, List<Callback>> pending = new LinkedHashMap<>();
    private long cacheBytes;
    private boolean closed;

    public MapMetadataRepository() {
        this(new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING_FILES), new ThreadFactory() {
                    @Override public Thread newThread(Runnable task) {
                        Thread thread = new Thread(task, "wc3-map-metadata");
                        thread.setDaemon(true);
                        return thread;
                    }
                }), new MainDispatcher(), new Loader() {
                    @Override public Result read(File file) throws IOException { return readMap(file); }
                });
    }

    MapMetadataRepository(ExecutorService worker, Dispatcher dispatcher, Loader loader) {
        this.worker = worker;
        this.dispatcher = dispatcher;
        this.loader = loader;
    }

    /** All callbacks, including cache hits/errors, are asynchronous on the main thread. */
    public void load(File file, Callback callback) {
        if (callback == null) throw new IllegalArgumentException("Callback is required");
        synchronized (lock) { if (closed) return; }
        final Key key;
        try {
            key = Key.of(file);
        } catch (IOException | SecurityException e) {
            deliver(callback, failure(e));
            return;
        }
        synchronized (lock) {
            if (closed) return;
            CacheEntry hit = cache.get(key);
            if (hit != null) {
                deliver(callback, hit.result);
                return;
            }
            List<Callback> waiting = pending.get(key);
            if (waiting != null) {
                if (waiting.size() < MAX_WAITERS_PER_FILE) waiting.add(callback);
                else deliver(callback, new Result(null, null, "Too many requests for this map; please retry"));
                return;
            }
            if (pending.size() >= MAX_PENDING_FILES) {
                deliver(callback, new Result(null, null, "Map metadata queue is full; please retry"));
                return;
            }
            List<Callback> callbacks = new ArrayList<>();
            callbacks.add(callback);
            pending.put(key, callbacks);
            try {
                worker.execute(new Runnable() {
                    @Override public void run() { performLoad(key); }
                });
            } catch (RejectedExecutionException e) {
                pending.remove(key);
                deliver(callback, new Result(null, null, "Map metadata worker is unavailable; please retry"));
            }
        }
    }

    private void performLoad(Key key) {
        synchronized (lock) { if (closed || !pending.containsKey(key)) return; }
        Result result;
        try {
            result = loader.read(new File(key.path));
            if (result == null) throw new IOException("Map metadata reader returned no result");
            if (!key.equals(Key.of(new File(key.path)))) throw new IOException("Map changed while reading; please retry");
        } catch (IOException | RuntimeException e) {
            result = failure(e);
        }
        synchronized (lock) {
            List<Callback> waiting = pending.remove(key);
            if (closed || waiting == null) return;
            // Errors are never cached: retry must actually retry even with an unchanged fingerprint.
            if (result.metadata != null && result.error == null) putCache(key, result);
            for (Callback callback : waiting) deliver(callback, result);
        }
    }

    private void deliver(final Callback callback, final Result result) {
        synchronized (lock) {
            if (closed) return;
            dispatcher.post(new Runnable() {
                @Override public void run() {
                    synchronized (lock) {
                        if (!closed) callback.onLoaded(result);
                    }
                }
            });
        }
    }

    private void putCache(Key key, Result result) {
        long weight = estimateBytes(result);
        // Drop older revisions of the same path even before reaching the cache bound.
        Iterator<Map.Entry<Key, CacheEntry>> iterator = cache.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Key, CacheEntry> entry = iterator.next();
            if (entry.getKey().path.equals(key.path)) {
                cacheBytes -= entry.getValue().bytes;
                iterator.remove();
            }
        }
        if (weight > MAX_CACHE_BYTES) return;
        cache.put(key, new CacheEntry(result, weight));
        cacheBytes += weight;
        iterator = cache.entrySet().iterator();
        while ((cache.size() > MAX_CACHE_ENTRIES || cacheBytes > MAX_CACHE_BYTES) && iterator.hasNext()) {
            cacheBytes -= iterator.next().getValue().bytes;
            iterator.remove();
        }
        // Do not recycle evicted bitmaps: a visible ImageView may still own the returned reference.
    }

    private static long estimateBytes(Result result) {
        MapMetadata map = result.metadata;
        long characters = (long) map.name.length() + map.author.length() + map.description.length() + map.suggestedPlayers.length();
        for (MapMetadata.Player player : map.players) characters += player.name.length();
        for (MapMetadata.Force force : map.forces) characters += force.name.length();
        return 1024 + characters * 2 + (result.preview == null ? 0 : result.preview.getAllocationByteCount());
    }

    static Result readMap(File file) throws IOException {
        try (MpqArchive archive = new MpqArchive(file)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            if (w3i == null) throw new IOException("The archive has no war3map.w3i map metadata");
            byte[] wts = null;
            String warning = null;
            try {
                wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            } catch (IOException e) {
                warning = "Map strings could not be read: " + message(e);
            }
            MapMetadata metadata;
            try {
                metadata = W3iParser.parse(w3i, wts);
            } catch (IOException e) {
                if (wts == null) throw e;
                // A damaged localization table is not a reason to hide the map's slots and dimensions.
                metadata = W3iParser.parse(w3i);
                warning = "Map strings could not be resolved: " + message(e);
            }
            Bitmap preview = null;
            try {
                preview = MapPreviewDecoder.readPreview(archive, (metadata.flags & 1) == 0);
            } catch (IOException | RuntimeException ignored) {
                // Preview decoding is best effort, independent from W3I metadata success.
            }
            return new Result(metadata, preview, warning);
        }
    }

    private static Result failure(Exception e) { return new Result(null, null, message(e)); }

    private static String message(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? "Unable to read map metadata" : message;
    }

    @Override public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            pending.clear();
            cache.clear();
            cacheBytes = 0;
            dispatcher.clear();
        }
        worker.shutdownNow();
    }

    private static final class MainDispatcher implements Dispatcher {
        private final Handler handler = new Handler(Looper.getMainLooper());
        @Override public void post(Runnable action) { handler.post(action); }
        @Override public void clear() { handler.removeCallbacksAndMessages(null); }
    }

    private static final class CacheEntry {
        final Result result;
        final long bytes;
        CacheEntry(Result result, long bytes) { this.result = result; this.bytes = bytes; }
    }

    private static final class Key {
        final String path;
        final long size;
        final long modified;
        Key(String path, long size, long modified) {
            this.path = path;
            this.size = size;
            this.modified = modified;
        }
        static Key of(File file) throws IOException {
            if (file == null) throw new IOException("No map selected");
            File canonical = file.getCanonicalFile();
            if (!canonical.isFile()) throw new IOException("Map file is missing or is not a regular file");
            return new Key(canonical.getPath(), canonical.length(), canonical.lastModified());
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return path.equals(key.path) && size == key.size && modified == key.modified;
        }
        @Override public int hashCode() {
            int hash = path.hashCode();
            hash = 31 * hash + (int) (size ^ (size >>> 32));
            return 31 * hash + (int) (modified ^ (modified >>> 32));
        }
    }
}
