package com.winlator.wc3;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.winlator.wc3.MapFormatFixtures.*;
import static org.junit.Assert.*;

public class MapMetadataRepositoryTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private File file() throws IOException {
        File file = temporary.newFile();
        Files.write(file.toPath(), new byte[]{1});
        return file;
    }

    private static MapMetadataRepository.Result success() throws IOException {
        return new MapMetadataRepository.Result(W3iParser.parse(w3i(18), wts()), null, null);
    }

    @Test public void deduplicatesCanonicalPathsAndDeliversOnDispatcher() throws Exception {
        ManualWorker worker = new ManualWorker();
        ManualDispatcher main = new ManualDispatcher();
        AtomicInteger reads = new AtomicInteger();
        MapMetadataRepository.Result expected = success();
        try (MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> { reads.incrementAndGet(); return expected; })) {
            File file = file();
            List<MapMetadataRepository.Result> delivered = new ArrayList<>();
            repo.load(file, delivered::add);
            repo.load(new File(file.getParentFile(), "." + File.separator + file.getName()), delivered::add);
            assertEquals(1, worker.tasks.size());
            assertEquals(0, reads.get());
            assertTrue(delivered.isEmpty());
            worker.drain();
            assertEquals(1, reads.get());
            assertTrue(delivered.isEmpty());
            main.drain();
            assertEquals(2, delivered.size());
            assertSame(expected, delivered.get(0));
            repo.load(file, delivered::add);
            assertEquals(0, worker.tasks.size());
            assertEquals(2, delivered.size());
            main.drain();
            assertEquals(3, delivered.size());
        }
        assertTrue(worker.isShutdown());
    }

    @Test public void cachesBySizeAndMtimeAndBoundsEntryCount() throws Exception {
        ManualWorker worker = new ManualWorker();
        ManualDispatcher main = new ManualDispatcher();
        AtomicInteger reads = new AtomicInteger();
        MapMetadataRepository.Result expected = success();
        try (MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> { reads.incrementAndGet(); return expected; })) {
            File first = file();
            repo.load(first, result -> {}); worker.drain(); main.drain();
            long originalTime = first.lastModified();
            Files.write(first.toPath(), new byte[]{1, 2});
            assertTrue(first.setLastModified(originalTime));
            repo.load(first, result -> {}); worker.drain(); main.drain();
            assertEquals(2, reads.get());
            assertTrue(first.setLastModified(originalTime + 10000));
            repo.load(first, result -> {}); worker.drain(); main.drain();
            assertEquals(3, reads.get());
            for (int i = 0; i < 12; i++) {
                repo.load(file(), result -> {}); worker.drain(); main.drain();
            }
            repo.load(first, result -> {}); worker.drain(); main.drain();
            assertEquals(16, reads.get());
        }
    }

    @Test public void errorsAndWarningsAreNotCachedAndRetryReadsAgain() throws Exception {
        for (boolean warning : new boolean[]{false, true}) {
            ManualWorker worker = new ManualWorker();
            ManualDispatcher main = new ManualDispatcher();
            AtomicInteger reads = new AtomicInteger();
            MapMetadataRepository.Result ok = success();
            try (MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> {
                if (reads.incrementAndGet() == 1) return new MapMetadataRepository.Result(warning ? ok.metadata : null, null, "try again");
                return ok;
            })) {
                File file = file();
                List<MapMetadataRepository.Result> results = new ArrayList<>();
                repo.load(file, results::add); worker.drain(); main.drain();
                assertNotNull(results.get(0).error);
                repo.load(file, results::add); worker.drain(); main.drain();
                assertEquals(2, reads.get());
                assertNull(results.get(1).error);
            }
        }
    }

    @Test public void closeDropsQueuedWorkAndQueuedCallbacksAndIsIdempotent() throws Exception {
        ManualWorker worker = new ManualWorker();
        ManualDispatcher main = new ManualDispatcher();
        MapMetadataRepository.Result ok = success();
        AtomicInteger calls = new AtomicInteger();
        MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> ok);
        File file = file();
        repo.load(file, result -> calls.incrementAndGet());
        worker.drain();
        List<Runnable> alreadyPosted = new ArrayList<>(main.tasks);
        repo.load(file(), result -> calls.incrementAndGet());
        repo.close();
        repo.close();
        for (Runnable runnable : alreadyPosted) runnable.run();
        worker.drain(); main.drain();
        repo.load(file, result -> calls.incrementAndGet());
        assertEquals(0, calls.get());
        assertTrue(worker.isShutdown());
        assertTrue(worker.tasks.isEmpty());
        assertTrue(main.tasks.isEmpty());
    }

    @Test public void staleReadIsReportedAndNeverCached() throws Exception {
        ManualWorker worker = new ManualWorker();
        ManualDispatcher main = new ManualDispatcher();
        AtomicInteger reads = new AtomicInteger();
        MapMetadataRepository.Result ok = success();
        try (MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> {
            if (reads.incrementAndGet() == 1) Files.write(file.toPath(), new byte[]{1, 2, 3});
            return ok;
        })) {
            List<MapMetadataRepository.Result> results = new ArrayList<>();
            File file = file();
            repo.load(file, results::add); worker.drain(); main.drain();
            assertNull(results.get(0).metadata);
            assertTrue(results.get(0).error.contains("changed"));
            repo.load(file, results::add); worker.drain(); main.drain();
            assertSame(ok, results.get(1));
            assertEquals(2, reads.get());
        }
    }

    @Test public void limitsPendingFilesAndWaitersAndReportsMissingFilesAsync() throws Exception {
        ManualWorker worker = new ManualWorker();
        ManualDispatcher main = new ManualDispatcher();
        MapMetadataRepository.Result ok = success();
        try (MapMetadataRepository repo = new MapMetadataRepository(worker, main, file -> ok)) {
            List<MapMetadataRepository.Result> errors = new ArrayList<>();
            File same = file();
            for (int i = 0; i < 33; i++) repo.load(same, errors::add);
            for (int i = 0; i < 64; i++) repo.load(file(), errors::add);
            repo.load(new File(temporary.getRoot(), "does-not-exist"), errors::add);
            assertEquals(64, worker.tasks.size());
            assertTrue(errors.isEmpty());
            main.drain();
            assertEquals(3, errors.size());
            for (MapMetadataRepository.Result result : errors) assertNotNull(result.error);
        }
    }

    @Test public void absentOrBrokenPreviewDoesNotFailMetadata() throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), archive(0, raw("war3map.w3i", w3i(25)), raw("war3map.wts", wts()),
                raw("war3mapPreview.tga", new byte[]{1, 2, 3})));
        MapMetadataRepository.Result result = MapMetadataRepository.readMap(file);
        assertEquals("测试地图", result.metadata.name);
        assertNull(result.preview);
        assertNull(result.error);
    }

    @Test public void malformedOptionalStringsPreserveMetadataWithWarning() throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), archive(0, raw("war3map.w3i", w3i(18)), raw("war3map.wts", new byte[]{1})));
        MapMetadataRepository.Result result = MapMetadataRepository.readMap(file);
        assertNotNull(result.metadata);
        assertEquals("TRIGSTR_001", result.metadata.name);
        assertNotNull(result.error);
    }

    @Test public void missingW3iAndInvalidArchiveFailWithoutFabricatedMetadata() throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), archive(0, raw("unrelated", new byte[]{1})));
        assertThrows(IOException.class, () -> MapMetadataRepository.readMap(file));
        Files.write(file.toPath(), new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> MapMetadataRepository.readMap(file));
    }

    private static final class ManualDispatcher implements MapMetadataRepository.Dispatcher {
        final List<Runnable> tasks = new ArrayList<>();
        @Override public void post(Runnable task) { tasks.add(task); }
        @Override public void clear() { tasks.clear(); }
        void drain() { while (!tasks.isEmpty()) tasks.remove(0).run(); }
    }

    private static final class ManualWorker extends AbstractExecutorService {
        final List<Runnable> tasks = new ArrayList<>();
        boolean closed;
        @Override public void shutdown() { closed = true; }
        @Override public List<Runnable> shutdownNow() { closed = true; tasks.clear(); return Collections.emptyList(); }
        @Override public boolean isShutdown() { return closed; }
        @Override public boolean isTerminated() { return closed && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long time, TimeUnit unit) { return isTerminated(); }
        @Override public void execute(Runnable command) { tasks.add(command); }
        void drain() { while (!tasks.isEmpty()) tasks.remove(0).run(); }
    }
}
