package vip.mate.tool.document;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Only verified raster images may render inline; active documents always download. */
public final class SafeFileResponse {
    private SafeFileResponse() {}
    public static HttpHeaders headers(Path path, String claimedMime) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            return headers(path.getFileName().toString(), claimedMime, stream.readNBytes(16));
        }
    }
    public static HttpHeaders headers(String filename, String claimedMime, byte[] prefix) {
        String name = filename == null ? "download" : filename.replaceAll("[\\p{Cntrl}\\\\/\"]", "_");
        String mime = rasterMime(name, prefix);
        boolean inline = mime != null;
        if (mime == null) mime = safeDownloadMime(claimedMime);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(mime));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "sandbox; default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set(HttpHeaders.CONTENT_DISPOSITION, (inline ? "inline" : "attachment")
                + "; filename*=UTF-8''" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        return headers;
    }
    private static String rasterMime(String name, byte[] bytes) {
        if (bytes == null) return null;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png") && bytes.length >= 8 && (bytes[0] & 255) == 137
                && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71
                && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) return "image/png";
        if ((lower.endsWith(".jpg") || lower.endsWith(".jpeg")) && bytes.length >= 3
                && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255) return "image/jpeg";
        if (lower.endsWith(".gif") && bytes.length >= 6) {
            String magic = new String(bytes, 0, 6, StandardCharsets.US_ASCII);
            if (magic.equals("GIF87a") || magic.equals("GIF89a")) return "image/gif";
        }
        if (lower.endsWith(".webp") && bytes.length >= 12
                && new String(bytes, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                && new String(bytes, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return "image/webp";
        return null;
    }
    private static String safeDownloadMime(String claimed) {
        if (claimed == null) return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        String mime = claimed.toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
        return switch (mime) {
            case "application/pdf", "application/zip", "application/msword", "application/vnd.ms-excel",
                    "application/vnd.ms-powerpoint", "text/plain", "text/csv",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "audio/mpeg", "audio/wav", "audio/mp4", "video/mp4", "video/webm" -> mime;
            default -> MediaType.APPLICATION_OCTET_STREAM_VALUE;
        };
    }
}
