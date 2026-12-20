package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.workspace.PathGuard;
import io.quarkus.runtime.annotations.RegisterForReflection;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Zero-JNI pure-Java GZIP codec for compressing large sanitized audit payloads in H2 LOB columns
 * with bounded decompression protection against zip-bomb expansion.
 */
@RegisterForReflection
public final class PayloadCodec {

    public static final String CODEC_GZIP = "GZIP";
    public static final int DEFAULT_MAX_UNCOMPRESSED_BYTES = PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES;
    private static final int BUFFER_SIZE = 4096;

    private PayloadCodec() {
    }

    public static String truncateToUtf8Bytes(String text, int maxBytes) {
        if (maxBytes <= 0 || text.isEmpty()) {
            return "";
        }
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int usedBytes = 0;
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            int charCount = Character.charCount(codePoint);
            int utf8Len = utf8ByteLength(codePoint);
            if (usedBytes + utf8Len > maxBytes) {
                break;
            }
            usedBytes += utf8Len;
            index += charCount;
        }
        return text.substring(0, index);
    }

    private static int utf8ByteLength(int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return 3;
        }
        return 4;
    }

    public static byte[] compress(String text) {
        if (text.isEmpty()) {
            return new byte[0];
        }
        byte[] rawBytes = text.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(rawBytes.length, 512));
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(rawBytes);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to compress audit payload", ex);
        }
        return out.toByteArray();
    }

    public static String decompress(byte[] compressed) {
        return decompress(compressed, DEFAULT_MAX_UNCOMPRESSED_BYTES);
    }

    public static String decompress(byte[] compressed, int maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        if (compressed.length == 0) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_SIZE];
        long totalRead = 0L;
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                totalRead += read;
                if (totalRead > maxBytes) {
                    throw new IllegalStateException(
                        "Compressed payload exceeded maximum allowed uncompressed size of " + maxBytes + " bytes"
                    );
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to decompress audit payload", ex);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
