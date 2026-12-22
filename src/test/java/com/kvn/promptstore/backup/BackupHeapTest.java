package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import com.sun.management.GarbageCollectionNotificationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.web.server.LocalServerPort;
import com.kvn.promptstore.ApiTestSupport;

/**
 * More pictures than the service has memory (PBACKUP-30): with 1 GB of them, Back up now, downloading the backup,
 * restoring it from the backups folder and through Import, and four 90 MB pictures opened at once all work in a
 * 512 MB heap, over real HTTP. Slow (minutes) and heavy on the disk, so only on request:
 * {@code mvn test -Dtest=BackupHeapTest -Dpromptstore.heapTest=true -DargLine=-Xmx512m}.
 */
@EnabledIfSystemProperty(named = "promptstore.heapTest", matches = "true")
class BackupHeapTest extends ApiTestSupport {

    private static final Path DIR = Path.of("target/test-backups");
    private static final int PICTURES = 12;
    private static final int PICTURE_MB = 90;

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @AfterEach
    void tidy() throws IOException {
        jdbc.sql("TRUNCATE attachment").update();
        try (var files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                Files.deleteIfExists(f);
            }
        }
    }

    /** {@code PICTURE_MB} MB of random bytes (they don't pack), made by the database; its id is its SHA-256. */
    private List<String> seed() {
        List<String> ids = new ArrayList<>();
        int rows = PICTURE_MB * (1 << 20) / 16; // an md5 is 16 bytes
        for (int i = 0; i < PICTURES; i++) {
            ids.add(jdbc.sql("""
                    insert into attachment(sha256, content_type, filename, size_bytes, data)
                    select encode(sha256(d), 'hex'), 'image/png', 'big.png', length(d), d
                    from (select decode(string_agg(md5(random()::text || g::text), ''), 'hex') d
                          from generate_series(1, ?) g) x
                    returning sha256""").param(rows).query(String.class).single());
        }
        return ids;
    }

    private static List<MemoryPoolMXBean> heap() {
        return ManagementFactory.getMemoryPoolMXBeans().stream().filter(p -> p.getType() == MemoryType.HEAP).toList();
    }

    /**
     * Runs {@code step}, then says how long it took and how much of the heap it kept: the most still in use after a
     * collection (what the step held on to; in use before one is no measure, the young pools fill up before each), and
     * the old generation's peak (where large arrays go).
     */
    private <T> T measured(String what, Callable<T> step) throws Exception {
        System.gc();
        heap().forEach(MemoryPoolMXBean::resetPeakUsage);
        AtomicLong kept = new AtomicLong();
        NotificationListener afterEach = (notice, handback) -> {
            if (GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notice.getType())) {
                var info = GarbageCollectionNotificationInfo.from((CompositeData) notice.getUserData()).getGcInfo();
                long used = info.getMemoryUsageAfterGc().entrySet().stream()
                        .filter(e -> heap().stream().anyMatch(p -> p.getName().equals(e.getKey())))
                        .mapToLong(e -> e.getValue().getUsed()).sum();
                kept.accumulateAndGet(used, Math::max);
            }
        };
        List<NotificationEmitter> collectors = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .filter(NotificationEmitter.class::isInstance).map(NotificationEmitter.class::cast).toList();
        collectors.forEach(c -> c.addNotificationListener(afterEach, null, null));
        long started = System.nanoTime();
        T result;
        try {
            result = step.call();
        } finally {
            for (NotificationEmitter c : collectors) {
                c.removeNotificationListener(afterEach);
            }
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        long old = heap().stream().filter(p -> p.getName().contains("Old")).mapToLong(p -> p.getPeakUsage().getUsed())
                .sum();
        System.out.printf("HEAPTEST %-38s %7d ms  most kept after a collection %4d MB, old generation peak %4d MB "
                + "(heap %d MB)%n", what, ms, kept.get() >> 20, old >> 20, Runtime.getRuntime().maxMemory() >> 20);
        return result;
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> post(String path, HttpRequest.BodyPublisher body) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/gzip")
                .timeout(Duration.ofMinutes(30)).POST(body).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Reads the answer to its end without keeping it: how many bytes came. */
    private long download(String path) throws Exception {
        HttpResponse<InputStream> got = http.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofMinutes(30))
                .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(got.statusCode()).as(path).isEqualTo(200);
        try (InputStream in = got.body()) {
            return in.transferTo(java.io.OutputStream.nullOutputStream());
        }
    }

    @Test
    void aGigabyteOfPicturesIsBackedUpDownloadedAndRestoredInA512MbHeap() throws Exception {
        assertThat(Runtime.getRuntime().maxMemory()).as("run with -DargLine=-Xmx512m: a larger heap proves nothing")
                .isLessThanOrEqualTo(512L << 20);
        List<String> ids = measured("seed " + PICTURES + " x " + PICTURE_MB + " MB pictures", this::seed);
        long stored = jdbc.sql("select sum(size_bytes) from attachment").query(Long.class).single();
        assertThat(stored).isGreaterThanOrEqualTo(1L << 30);

        HttpResponse<String> written = measured("Back up now", () -> post("/api/backup/run",
                HttpRequest.BodyPublishers.noBody()));
        assertThat(written.statusCode()).as(written.body()).isEqualTo(201);
        String name = json.readTree(written.body()).get("name").asString();
        Path file = DIR.resolve(name);

        long bytes = measured("download the backup", () -> download("/api/backup/files/" + name));
        assertThat(bytes).isEqualTo(Files.size(file));

        ExecutorService four = Executors.newFixedThreadPool(4);
        try {
            List<Long> sizes = measured("open four " + PICTURE_MB + " MB pictures at once", () -> {
                List<Future<Long>> each = new ArrayList<>();
                for (String id : ids.subList(0, 4)) {
                    each.add(four.submit(() -> download("/api/attachments/" + id + "/big.png")));
                }
                List<Long> got = new ArrayList<>();
                for (Future<Long> f : each) {
                    got.add(f.get());
                }
                return got;
            });
            assertThat(sizes).containsOnly((long) PICTURE_MB << 20);
        } finally {
            four.shutdownNow();
        }

        jdbc.sql("TRUNCATE attachment").update();
        HttpResponse<String> restored = measured("restore it from the backups folder", () -> post(
                "/api/backup/files/" + name + "/restore", HttpRequest.BodyPublishers.noBody()));
        assertThat(restored.statusCode()).as(restored.body()).isEqualTo(200);
        assertThat(json.readTree(restored.body()).get("attachmentsImported").asInt()).isEqualTo(PICTURES);

        jdbc.sql("TRUNCATE attachment").update();
        HttpResponse<String> imported = measured("restore it through Import", () -> post("/api/backup/import",
                HttpRequest.BodyPublishers.ofFile(file)));
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(json.readTree(imported.body()).get("attachmentsImported").asInt()).isEqualTo(PICTURES);
        assertThat(jdbc.sql("select count(*) from attachment where encode(sha256(data), 'hex') = sha256")
                .query(Long.class).single()).as("every picture back, byte for byte").isEqualTo(PICTURES);
    }
}
