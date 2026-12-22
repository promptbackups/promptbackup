package com.kvn.promptstore.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.server.ResponseStatusException;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.database.DatabaseStatus;

class AttachmentApiTest extends ApiTestSupport {

    /** PNG signature + some bytes: enough for type sniffing, nobody decodes it. */
    static final byte[] PNG = bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8);
    static final byte[] JPEG = bytes(0xFF, 0xD8, 0xFF, 0xE0, 9, 9, 9, 9);
    static final byte[] MP4 = bytes(0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0);

    static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        return b;
    }

    private MvcTestResult upload(byte[] body, String type, String query) {
        return mvc.post().uri("/api/attachments" + query).contentType(type).content(body).exchange();
    }

    @Test
    void anUploadIsStoredOnceAndServedBack() {
        String sha = AttachmentService.sha256(PNG);
        var first = upload(PNG, "image/png", "?filename=My Chart (1).webp&sourceUrl=https://cdn.example/a/chart.png");
        assertThat(first).hasStatus(201);
        assertThat((String) read(first, "$.id")).isEqualTo(sha);
        assertThat((String) read(first, "$.url")).isEqualTo("/api/attachments/" + sha + "/My-Chart-1.png");
        assertThat((String) read(first, "$.contentType")).isEqualTo("image/png");
        assertThat(readLong(first, "$.size")).isEqualTo(PNG.length);
        assertThat((String) read(first, "$.sourceUrl")).isEqualTo("https://cdn.example/a/chart.png");

        var again = upload(PNG, "image/png", "?filename=other.png");
        assertThat(again).hasStatus(200);
        assertThat((String) read(again, "$.url")).isEqualTo("/api/attachments/" + sha + "/My-Chart-1.png");
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isEqualTo(1L);

        for (String uri : new String[] {"/api/attachments/" + sha + "/My-Chart-1.png", "/api/attachments/" + sha,
                "/api/attachments/" + sha.toUpperCase() + "/any-name.gif"}) {
            MvcTestResult served = get(uri);
            assertThat(served).hasStatusOk();
            assertThat(served.getResponse().getContentAsByteArray()).isEqualTo(PNG);
            assertThat(served.getResponse().getContentType()).isEqualTo("image/png");
            assertThat(served.getResponse().getHeader("Content-Security-Policy")).contains("sandbox")
                    .contains("default-src 'none'");
            assertThat(served.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(served.getResponse().getHeader("Cache-Control")).contains("immutable");
            assertThat(served.getResponse().getHeader("Content-Disposition"))
                    .isEqualTo("inline; filename=\"My-Chart-1.png\"");
        }
    }

    @Test
    void theTypeIsSniffedWhenTheDeclaredOneIsNotMedia() {
        var jpeg = upload(JPEG, "application/octet-stream", "?sourceUrl=https://img.example/x/photo.webp?size=2");
        assertThat(jpeg).hasStatus(201);
        assertThat((String) read(jpeg, "$.contentType")).isEqualTo("image/jpeg");
        assertThat((String) read(jpeg, "$.filename")).isEqualTo("photo.jpg");

        var video = upload(MP4, "binary/octet-stream", "");
        assertThat((String) read(video, "$.contentType")).isEqualTo("video/mp4");
        assertThat((String) read(video, "$.filename")).isEqualTo("video.mp4");

        var svg = upload("<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8), "text/plain", "");
        assertThat((String) read(svg, "$.contentType")).isEqualTo("image/svg+xml");
    }

    @Test
    void onlyNonEmptyMediaIsAccepted() {
        var html = upload("<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8), "text/html", "");
        assertThat(html).hasStatus(415);
        assertThat((String) read(html, "$.detail")).contains("images, video and audio");
        assertThat(upload(new byte[0], "image/png", "")).hasStatus(400);
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
    }

    @Test
    void unknownOrMalformedIdsAreNotFound() {
        assertThat(get("/api/attachments/" + "a".repeat(64))).hasStatus(404);
        assertThat(get("/api/attachments/not-a-hash/x.png")).hasStatus(404);
    }

    @Test
    void videosCanBeServedInRanges() {
        String url = read(upload(MP4, "video/mp4", "?filename=clip"), "$.url");
        MvcTestResult part = mvc.get().uri(url).header("Range", "bytes=4-7").exchange();
        assertThat(part).hasStatus(206);
        assertThat(part.getResponse().getContentAsByteArray()).isEqualTo(Arrays.copyOfRange(MP4, 4, 8));
        assertThat(part.getResponse().getHeader("Content-Range")).isEqualTo("bytes 4-7/" + MP4.length);
    }

    @Test
    void filesOverTheLimitAreRefused() {
        var small = new AttachmentService(getBean(AttachmentRepository.class), getBean(DatabaseStatus.class), 8, 24);
        assertThatThrownBy(() -> small.store(new ByteArrayInputStream(PNG), -1, "image/png", null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("MB limit");
        assertThatThrownBy(() -> small.store(new ByteArrayInputStream(PNG), PNG.length, "image/png", null, null))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(413));
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
    }

    @Test
    void cleanUpDeletesOnlyOldAttachmentsThatNothingMentions() {
        String used = read(upload(PNG, "image/png", "?filename=used"), "$.id");
        String usedByPrompt = read(upload(MP4, "video/mp4", ""), "$.id");
        String unused = read(upload(JPEG, "image/jpeg", ""), "$.id");
        String fresh = read(upload("<svg/>".getBytes(StandardCharsets.UTF_8), "image/svg+xml", ""), "$.id");
        jdbc.sql("update attachment set created_at = now() - interval '2 days' where sha256 <> ?").param(fresh).update();
        postJson("/api/notes", Map.of("workspace", "w", "title", "With image",
                "content", "See ![chart](/api/attachments/" + used + "/used.png)"));
        postJson("/api/prompts", Map.of("workspace", "w", "prompt", "video?",
                "response", "![clip](/api/attachments/" + usedByPrompt + "/video.mp4)"));

        assertThat(getBean(AttachmentService.class).deleteUnreferenced()).isEqualTo(1);

        assertThat(jdbc.sql("select sha256 from attachment order by sha256").query(String.class).list())
                .containsExactlyInAnyOrder(used, usedByPrompt, fresh).doesNotContain(unused);
    }

    @Test
    void aFileFoundInADownloadIsHeldOnceNotTwiceWhileItIsStored() throws Exception {
        byte[] wav = new byte[24 << 20]; // a 24 MB voice clip
        new java.util.Random(8).nextBytes(wav);
        System.arraycopy(new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E'}, 0, wav, 0, 12);
        AttachmentService attachments = getBean(AttachmentService.class);
        attachments.keepFound(new ByteArrayInputStream(new byte[] {'G', 'I', 'F', '8'}), 4, "warm-up");
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();

        long before = threads.getThreadAllocatedBytes(thread);
        var stored = attachments.keepFound(new ByteArrayInputStream(wav), wav.length, "voice").orElseThrow();
        long allocated = threads.getThreadAllocatedBytes(thread) - before;

        assertThat(stored.created()).isTrue();
        assertThat(stored.attachment().size()).isEqualTo(wav.length);
        assertThat(allocated).as("bytes allocated to keep a %d-byte file", wav.length).isLessThan(wav.length * 3L / 2);
        assertThat(jdbc.sql("select data from attachment where sha256 = ?").param(stored.attachment().id())
                .query(byte[].class).single()).isEqualTo(wav);
    }

    @Test
    void aSizeClaimedButNotSentReservesNoMoreThanAFewMegabytes() throws Exception {
        AttachmentService attachments = getBean(AttachmentService.class);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        long claimed = attachments.maxBytes(); // what an upload's Content-Length or a .zip's directory may say
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 9, 9, 9, 9};
        attachments.keepFound(new ByteArrayInputStream(png), png.length, "warm-up");

        long before = threads.getThreadAllocatedBytes(thread);
        var uploaded = attachments.store(new ByteArrayInputStream(png), claimed, "image/png", "p.png", null);
        long upload = threads.getThreadAllocatedBytes(thread) - before;
        before = threads.getThreadAllocatedBytes(thread);
        var found = attachments.keepFound(new ByteArrayInputStream(png), claimed, "p").orElseThrow();
        long fromZip = threads.getThreadAllocatedBytes(thread) - before;

        assertThat(uploaded.attachment().size()).isEqualTo(png.length);
        assertThat(found.attachment().id()).isEqualTo(uploaded.attachment().id());
        // 60 uploads held this way took a 512 MB app down while each set 8 MiB aside
        assertThat(upload).as("bytes allocated for an upload saying %,d", claimed).isLessThan(1L << 20);
        assertThat(fromZip).as("bytes allocated for a file saying %,d", claimed).isLessThan(1L << 20);
    }

    /**
     * An upload is read as it comes, whatever its Content-Length says: memory follows what was sent. Five senders of
     * 16 MiB under a 100 MB claim ran a 512 MB app out of heap when the claim set the rest aside.
     */
    @Test
    void anUploadHoldsWhatWasSentNotWhatWasClaimed() throws Exception {
        AttachmentService attachments = getBean(AttachmentService.class);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        byte[] sent = new byte[16 << 20]; // no picture: read, then refused
        new java.util.Random(4).nextBytes(sent);
        sent[0] = 0;

        long before = threads.getThreadAllocatedBytes(thread);
        // a request body is a plain stream (no ByteArrayInputStream shortcuts)
        assertThatThrownBy(() -> attachments.store(new java.io.FilterInputStream(new ByteArrayInputStream(sent)) {
        }, attachments.maxBytes(), "application/octet-stream", "h.bin", null)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Only images, video and audio");
        long allocated = threads.getThreadAllocatedBytes(thread) - before;

        assertThat(allocated).as("bytes allocated for %,d sent of %,d said", sent.length, attachments.maxBytes())
                .isLessThan(3L * sent.length);
    }

    /**
     * What is set aside follows what has come, never more than 8 times that: a sender that claims the limit, sends a
     * little and then stops holds little, however much it sent first.
     */
    @Test
    void whatIsSetAsideForAFileFollowsWhatHasCome() throws Exception {
        AttachmentService attachments = getBean(AttachmentService.class);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        byte[] sent = new byte[9 << 20]; // no picture: nothing is stored, only read
        new java.util.Random(3).nextBytes(sent);
        sent[0] = 0;
        attachments.keepFound(new ByteArrayInputStream(new byte[16]), 16, "warm-up");

        long before = threads.getThreadAllocatedBytes(thread);
        assertThat(attachments.keepFound(new ByteArrayInputStream(sent), attachments.maxBytes(), "x")).isEmpty();
        long allocated = threads.getThreadAllocatedBytes(thread) - before;

        // 117 MiB when the first 8 MiB that came set the whole claimed size aside
        assertThat(allocated).as("bytes allocated for %,d sent of %,d said", sent.length, attachments.maxBytes())
                .isLessThan(6L * sent.length);
    }

    @Test
    void aFileFoundInADownloadIsReadWholeWhateverSizeItWasSaidToHave() throws Exception {
        AttachmentService attachments = getBean(AttachmentService.class);
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3, 4};
        for (long said : new long[] {png.length, 4, 0, 100, -1}) {
            var stored = attachments.keepFound(new ByteArrayInputStream(png), said, "p").orElseThrow();
            assertThat(jdbc.sql("select data from attachment where sha256 = ?").param(stored.attachment().id())
                    .query(byte[].class).single()).as("said %d", said).isEqualTo(png);
        }
        long limit = attachments.maxBytes();
        assertThatThrownBy(() -> attachments.keepFound(new ByteArrayInputStream(new byte[(int) limit + 1]), 8, "big"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("413");
        assertThat(attachments.keepFound(new ByteArrayInputStream(new byte[0]), 0, "empty")).isEmpty();
    }

    @Test
    void aFileFoundInADownloadIsKeptOnlyWhenItsBytesAreAPictureASoundOrAVideo() throws Exception {
        AttachmentService attachments = getBean(AttachmentService.class);
        byte[] page = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        byte[] exe = bytes('M', 'Z', 0x90, 0, 3, 0, 0, 0, 4, 0, 0, 0, 0xFF, 0xFF, 0, 0);
        for (byte[] notOne : List.of(page, exe)) { // whatever the download says it is
            assertThat(attachments.keepFound(new ByteArrayInputStream(notOne), notOne.length, "setup.png")).isEmpty();
        }
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();

        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8);
        byte[] tiff = bytes('I', 'I', '*', 0, 8, 0, 0, 0, 1, 2, 3, 4);
        byte[] bigEndianTiff = bytes('M', 'M', 0, '*', 0, 0, 0, 8, 1, 2, 3, 4); // as Macs and many scanners write it
        byte[] header = Arrays.copyOf(PNG, 8); // only a PNG's first bytes: a damaged picture, still one
        assertThat(type(attachments, svg)).isEqualTo("image/svg+xml");
        assertThat(type(attachments, tiff)).isEqualTo("image/tiff");
        assertThat(type(attachments, bigEndianTiff)).isEqualTo("image/tiff");
        byte[] mixedUp = bytes('M', 'M', '*', 0, 0, 0, 0, 8, 1, 2, 3, 4); // a little-endian mark in big-endian order
        assertThat(attachments.keepFound(new ByteArrayInputStream(mixedUp), mixedUp.length, "scan.tif")).isEmpty();
        assertThat(type(attachments, header)).isEqualTo("image/png");
        assertThat(type(attachments, MP4)).isEqualTo("video/mp4");
    }

    private static String type(AttachmentService attachments, byte[] bytes) throws java.io.IOException {
        return attachments.keepFound(new ByteArrayInputStream(bytes), bytes.length, "file").orElseThrow().attachment()
                .contentType();
    }

    @Test
    void aLargeFileIsServedWholeAndInRangesAcrossItsChunks() throws Exception {
        byte[] video = new byte[2 * StoredFile.CHUNK + 777];
        new java.util.Random(5).nextBytes(video);
        System.arraycopy(MP4, 0, video, 0, MP4.length);
        String url = "/api/attachments/" + getBean(AttachmentService.class)
                .keepFound(new ByteArrayInputStream(video), video.length, "clip").orElseThrow().attachment().id()
                + "/clip.mp4";

        MvcTestResult whole = get(url);
        assertThat(whole).hasStatusOk();
        assertThat(whole.getResponse().getContentAsByteArray()).isEqualTo(video);
        assertThat(whole.getResponse().getContentLengthLong()).isEqualTo(video.length);
        assertThat(whole.getResponse().getHeader("Content-Security-Policy")).contains("sandbox");
        assertThat(whole.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(whole.getResponse().getHeader("Content-Disposition")).isEqualTo("inline; filename=\"clip.mp4\"");

        int from = StoredFile.CHUNK - 5;
        MvcTestResult part = mvc.get().uri(url).header("Range", "bytes=" + from + "-" + (from + 20)).exchange();
        assertThat(part).hasStatus(206);
        assertThat(part.getResponse().getContentAsByteArray()).isEqualTo(Arrays.copyOfRange(video, from, from + 21));
        MvcTestResult tail = mvc.get().uri(url).header("Range", "bytes=-100").exchange();
        assertThat(tail).hasStatus(206);
        assertThat(tail.getResponse().getContentAsByteArray())
                .isEqualTo(Arrays.copyOfRange(video, video.length - 100, video.length));
    }
}
