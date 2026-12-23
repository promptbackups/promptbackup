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
import com.kvn.promptstore.support.RestartLoop;

/**
 * More pictures than the service has memory (PBACKUP-30): with 1 GB of them, Back up now, downloading the backup,
 * restoring it from the backups folder and through Import, and four 90 MB pictures opened at once all work in a
 * 512 MB heap, over real HTTP, and leave nothing behind in the backups folder; files made to fill the memory are read
 * past or refused. Slow (minutes) and heavy on the disk, so only on request: {@code mvn test -Pheap-test} (the
 * {@code heap-test} profile in pom.xml sets the heap, this test and {@code promptstore.heapTest=true}).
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

    private static void inA512MbHeap() {
        assertThat(Runtime.getRuntime().maxMemory()).as("run with mvn test -Pheap-test: a larger heap proves nothing")
                .isLessThanOrEqualTo(512L << 20);
    }

    /** What the steps left in the backups folder besides its backups and the record of starts: nothing. */
    private static List<String> leftovers() throws IOException {
        try (var files = Files.list(DIR)) {
            return files.map(f -> f.getFileName().toString())
                    .filter(n -> !BackupFiles.NAME.matcher(n).matches() && !n.equals(RestartLoop.FILE)).toList();
        }
    }

    @Test
    void aGigabyteOfPicturesIsBackedUpDownloadedAndRestoredInA512MbHeap() throws Exception {
        inA512MbHeap();
        List<String> ids = measured("seed " + PICTURES + " x " + PICTURE_MB + " MB pictures", this::seed);
        long stored = jdbc.sql("select sum(size_bytes) from attachment").query(Long.class).single();
        assertThat(stored).isGreaterThanOrEqualTo(1L << 30);

        HttpResponse<String> written = measured("Back up now", () -> post("/api/backup/run",
                HttpRequest.BodyPublishers.noBody()));
        assertThat(written.statusCode()).as(written.body()).isEqualTo(201);
        String name = json.readTree(written.body()).get("name").asString();
        Path file = DIR.resolve(name);
        assertThat(leftovers()).as("after Back up now").isEmpty();

        long bytes = measured("download the backup", () -> download("/api/backup/files/" + name));
        assertThat(bytes).isEqualTo(Files.size(file));

        ExecutorService four = Executors.newFixedThreadPool(4);
        try {
            List<Long> answers = new ArrayList<>(); // ms, for a page asking for its workspaces meanwhile
            List<Long> sizes = measured("open four " + PICTURE_MB + " MB pictures at once", () -> {
                List<Future<Long>> each = new ArrayList<>();
                for (String id : ids.subList(0, 4)) {
                    each.add(four.submit(() -> download("/api/attachments/" + id + "/big.png")));
                }
                while (each.stream().anyMatch(f -> !f.isDone())) {
                    long asked = System.nanoTime();
                    HttpResponse<String> listed = http.send(HttpRequest.newBuilder(uri("/api/workspaces"))
                            .timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertThat(listed.statusCode()).isEqualTo(200);
                    answers.add((System.nanoTime() - asked) / 1_000_000);
                    Thread.sleep(50);
                }
                List<Long> got = new ArrayList<>();
                for (Future<Long> f : each) {
                    got.add(f.get());
                }
                return got;
            });
            assertThat(sizes).containsOnly((long) PICTURE_MB << 20);
            System.out.printf("HEAPTEST the workspaces asked for %d times meanwhile: answered in at most %d ms%n",
                    answers.size(), answers.stream().mapToLong(Long::longValue).max().orElse(0));
            assertThat(answers).as("the app kept answering").isNotEmpty().allSatisfy(ms -> assertThat(ms)
                    .isLessThan(2_000L));
        } finally {
            four.shutdownNow();
        }

        jdbc.sql("TRUNCATE attachment").update();
        HttpResponse<String> restored = measured("restore it from the backups folder", () -> post(
                "/api/backup/files/" + name + "/restore", HttpRequest.BodyPublishers.noBody()));
        assertThat(restored.statusCode()).as(restored.body()).isEqualTo(200);
        assertThat(json.readTree(restored.body()).get("attachmentsImported").asInt()).isEqualTo(PICTURES);
        assertThat(leftovers()).as("after a restore from the backups folder").isEmpty();

        jdbc.sql("TRUNCATE attachment").update();
        HttpResponse<String> imported = measured("restore it through Import", () -> post("/api/backup/import",
                HttpRequest.BodyPublishers.ofFile(file)));
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(json.readTree(imported.body()).get("attachmentsImported").asInt()).isEqualTo(PICTURES);
        assertThat(jdbc.sql("select count(*) from attachment where encode(sha256(data), 'hex') = sha256")
                .query(Long.class).single()).as("every picture back, byte for byte").isEqualTo(PICTURES);
        assertThat(leftovers()).as("after Import").isEmpty();
    }

    /** A gzip file of {@code head}, {@code part} {@code times} over, then {@code tail}. */
    private static Path packed(Path file, String head, String part, long times, String tail) throws IOException {
        byte[] bytes = part.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(file), 1 << 16)) {
            gz.write(head.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (long i = 0; i < times; i++) {
                gz.write(bytes);
            }
            gz.write(tail.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return file;
    }

    /** Restores {@code file} as a copy from another PC, from a folder of copies chosen for it. */
    private HttpResponse<String> restoreAsACopy(Path file) throws Exception {
        Path shared = Files.createDirectories(Path.of("target/heap-test-copies")).toRealPath();
        String name = "promptbackup-20200101-000003.json.gz";
        Files.copy(file, shared.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        HttpResponse<String> chosen = http.send(HttpRequest.newBuilder(uri("/api/backup/copies"))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(java.util.Map.of("folder", shared.toString())))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(chosen.statusCode()).as(chosen.body()).isEqualTo(200);
        try {
            return post("/api/backup/copies/files/" + name + "/restore?fromElsewhere=true",
                    HttpRequest.BodyPublishers.noBody());
        } finally {
            http.send(HttpRequest.newBuilder(uri("/api/backup/copies")).DELETE().build(),
                    HttpResponse.BodyHandlers.discarding());
            Files.deleteIfExists(shared.resolve(name));
        }
    }

    @Test
    void filesMadeToFillTheMemoryAreReadPastOrRefusedInA512MbHeap() throws Exception {
        inA512MbHeap();
        Path made = Files.createDirectories(Path.of("target/heap-test-files"));
        // security review r2: 10,000,000 empty lists under a name PromptBackup doesn't write, in a few dozen KB
        Path r2 = packed(made.resolve("r2.json.gz"), "{\"format\":\"promptbackup-export\",\"version\":2,\"x\":[",
                "[],", 10_000_000, "[]],\"workspaces\":[{\"id\":1,\"name\":\"heap-r2\"}]}");
        // security review r1b: a picture with fields of 99,000,000 characters, in under 1 MB
        String huge = "abcdef0123456789".repeat(1 << 10);
        long times = 99_000_000L / huge.length();
        Path r1b = made.resolve("r1b.json.gz");
        try (var gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(r1b), 1 << 16)) {
            gz.write(("{\"format\":\"promptbackup-export\",\"version\":2,\"attachments\":[{").getBytes());
            for (String field : List.of("id", "contentType", "filename", "sourceUrl")) {
                gz.write(("\"" + field + "\":\"").getBytes());
                for (long i = 0; i < times; i++) {
                    gz.write(huge.getBytes());
                }
                gz.write("\",".getBytes());
            }
            gz.write("\"data\":\"iVBORw0KGgo=\"}]}".getBytes());
        }

        HttpResponse<String> imported = measured("r2 through Import", () -> post("/api/backup/import",
                HttpRequest.BodyPublishers.ofFile(r2)));
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(json.readTree(imported.body()).get("workspacesCreated").asInt()).as("the rest is read").isEqualTo(1);
        HttpResponse<String> copied = measured("r2 as a copy from another PC", () -> restoreAsACopy(r2));
        assertThat(copied.statusCode()).as(copied.body()).isEqualTo(400);
        assertThat(json.readTree(copied.body()).get("detail").asString()).startsWith("This backup has too many parts");

        String refused = "This file is not a PromptBackup export: an attachment in it has a field longer than 64 KB, "
                + "which PromptBackup never writes";
        for (String how : List.of("Import", "a copy from another PC")) {
            HttpResponse<String> answered = measured("r1b through " + how, () -> how.equals("Import")
                    ? post("/api/backup/import", HttpRequest.BodyPublishers.ofFile(r1b)) : restoreAsACopy(r1b));
            assertThat(answered.statusCode()).as(answered.body()).isEqualTo(400);
            assertThat(json.readTree(answered.body()).get("detail").asString()).isEqualTo(refused);
        }
        assertThat(leftovers()).isEmpty();
        jdbc.sql("delete from workspace where name = 'heap-r2'").update();
    }
}
