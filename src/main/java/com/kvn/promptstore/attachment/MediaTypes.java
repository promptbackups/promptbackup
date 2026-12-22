package com.kvn.promptstore.attachment;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The media types an attachment may have (images, video, audio) with the file extension each one is stored under. The
 * UI's Markdown renderer picks {@code <img>}, {@code <video>} or {@code <audio>} from that extension, so every stored
 * name ends in the extension of its type. A declared type outside the list is replaced by what the bytes look like.
 */
final class MediaTypes {

    static final Map<String, String> EXTENSIONS = new LinkedHashMap<>();

    static {
        EXTENSIONS.put("image/png", "png");
        EXTENSIONS.put("image/jpeg", "jpg");
        EXTENSIONS.put("image/gif", "gif");
        EXTENSIONS.put("image/webp", "webp");
        EXTENSIONS.put("image/avif", "avif");
        EXTENSIONS.put("image/svg+xml", "svg");
        EXTENSIONS.put("image/bmp", "bmp");
        EXTENSIONS.put("image/x-icon", "ico");
        EXTENSIONS.put("image/vnd.microsoft.icon", "ico");
        EXTENSIONS.put("image/heic", "heic");
        EXTENSIONS.put("image/tiff", "tif");
        EXTENSIONS.put("video/mp4", "mp4");
        EXTENSIONS.put("video/webm", "webm");
        EXTENSIONS.put("video/quicktime", "mov");
        EXTENSIONS.put("video/ogg", "ogv");
        EXTENSIONS.put("video/x-matroska", "mkv");
        EXTENSIONS.put("audio/mpeg", "mp3");
        EXTENSIONS.put("audio/mp4", "m4a");
        EXTENSIONS.put("audio/aac", "aac");
        EXTENSIONS.put("audio/ogg", "ogg");
        EXTENSIONS.put("audio/wav", "wav");
        EXTENSIONS.put("audio/x-wav", "wav");
        EXTENSIONS.put("audio/wave", "wav");
        EXTENSIONS.put("audio/webm", "weba");
        EXTENSIONS.put("audio/flac", "flac");
        EXTENSIONS.put("audio/opus", "opus");
    }

    private MediaTypes() {
    }

    /** The declared type when it is a supported one, otherwise the sniffed type of the bytes; empty if neither. */
    static Optional<String> resolve(String declared, byte[] data) {
        return supported(declared).or(() -> sniff(data));
    }

    /** The type when it is a supported one ("image/jpg" read as image/jpeg, parameters dropped); empty otherwise. */
    static Optional<String> supported(String declared) {
        String type = declared == null ? "" : declared.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (type.equals("image/jpg")) {
            type = "image/jpeg";
        }
        return EXTENSIONS.containsKey(type) ? Optional.of(type) : Optional.empty();
    }

    /** The supported type a file name's extension stands for ("photo.JPEG" → image/jpeg); empty for others. */
    static Optional<String> ofName(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot < 0 || name.indexOf('/', dot) >= 0) {
            return Optional.empty();
        }
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String wanted = switch (extension) {
            case "jpeg", "jpe" -> "jpg";
            case "tiff" -> "tif";
            default -> extension;
        };
        return EXTENSIONS.entrySet().stream().filter(e -> e.getValue().equals(wanted)).map(Map.Entry::getKey)
                .findFirst();
    }

    /** Recognises the common image, video and audio containers by their first bytes. */
    static Optional<String> sniff(byte[] d) {
        if (starts(d, 0, 0x89, 'P', 'N', 'G')) {
            return Optional.of("image/png");
        }
        if (starts(d, 0, 0xFF, 0xD8, 0xFF)) {
            return Optional.of("image/jpeg");
        }
        if (starts(d, 0, 'G', 'I', 'F', '8')) {
            return Optional.of("image/gif");
        }
        if (starts(d, 0, 'R', 'I', 'F', 'F') && starts(d, 8, 'W', 'E', 'B', 'P')) {
            return Optional.of("image/webp");
        }
        if (starts(d, 0, 'R', 'I', 'F', 'F') && starts(d, 8, 'W', 'A', 'V', 'E')) {
            return Optional.of("audio/wav");
        }
        if (starts(d, 4, 'f', 't', 'y', 'p') && d.length >= 12) {
            String brand = new String(d, 8, 4, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            return Optional.of(switch (brand) {
                case "avif", "avis" -> "image/avif";
                case "heic", "heix", "mif1", "msf1" -> "image/heic";
                case "m4a ", "m4b " -> "audio/mp4";
                case "qt  " -> "video/quicktime";
                default -> "video/mp4";
            });
        }
        if (starts(d, 0, 0x1A, 0x45, 0xDF, 0xA3)) {
            return Optional.of("video/webm");
        }
        if (starts(d, 0, 'O', 'g', 'g', 'S')) {
            return Optional.of("audio/ogg");
        }
        if (starts(d, 0, 'f', 'L', 'a', 'C')) {
            return Optional.of("audio/flac");
        }
        if (starts(d, 0, 'I', 'D', '3') || (d.length > 1 && (d[0] & 0xFF) == 0xFF && ((d[1] & 0xE0) == 0xE0))) {
            return Optional.of("audio/mpeg");
        }
        if (starts(d, 0, 'B', 'M')) {
            return Optional.of("image/bmp");
        }
        if (starts(d, 0, 0, 0, 1, 0)) {
            return Optional.of("image/x-icon");
        }
        String head = new String(d, 0, Math.min(d.length, 1024), StandardCharsets.UTF_8).stripLeading()
                .toLowerCase(Locale.ROOT);
        if (head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))) {
            return Optional.of("image/svg+xml");
        }
        return Optional.empty();
    }

    /**
     * "chart.png" for a type of image/png and a name or URL like ".../Chart(1).webp?x=1": the base name (letters,
     * digits, '.', '_', '-', at most 80 characters, its own extension dropped) plus the type's extension.
     */
    static String filename(String requested, String sourceUrl, String type) {
        String base = baseName(requested);
        if (base.isEmpty()) {
            base = baseName(lastPathSegment(sourceUrl));
        }
        if (base.isEmpty()) {
            base = type.substring(0, type.indexOf('/'));
        }
        return base + "." + EXTENSIONS.get(type);
    }

    private static String baseName(String name) {
        if (name == null) {
            return "";
        }
        String clean = name.replaceAll("[^A-Za-z0-9._-]+", "-");
        int dot = clean.lastIndexOf('.');
        if (dot > 0) {
            clean = clean.substring(0, dot);
        }
        clean = clean.replaceAll("^[-._]+|[-._]+$", "");
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }

    private static String lastPathSegment(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String path = URI.create(url.strip()).getPath();
            if (path == null) {
                return null;
            }
            int slash = path.lastIndexOf('/');
            return slash < 0 ? path : path.substring(slash + 1);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean starts(byte[] d, int offset, int... expected) {
        if (d.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((d[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
