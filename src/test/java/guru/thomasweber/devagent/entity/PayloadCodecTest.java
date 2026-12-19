package guru.thomasweber.devagent.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadCodecTest {

    @Test
    @DisplayName("Given empty string - when compressing and decompressing - then returns empty output without bytes")
    void testEmptyRoundTrip() {
        byte[] compressed = PayloadCodec.compress("");
        assertThat(compressed).isEmpty();
        assertThat(PayloadCodec.decompress(compressed)).isEmpty();
    }

    @Test
    @DisplayName("Given large compressible UTF-8 log - when compressing with GZIP - then shrinks significantly and round-trips identically")
    void testLargeLogCompressionRoundTrip() {
        String raw = ("[INFO] Running unit tests — UTF-8 check: äöüß\n").repeat(200);
        byte[] compressed = PayloadCodec.compress(raw);

        assertThat(compressed.length).isLessThan(raw.getBytes(StandardCharsets.UTF_8).length / 5);
        assertThat(PayloadCodec.decompress(compressed)).isEqualTo(raw);
    }

    @Test
    @DisplayName("Given compressed payload exceeding max uncompressed bytes - when decompressing - then throws IllegalStateException")
    void testRejectsOversizedDecompression() {
        String raw = "A".repeat(10_000);
        byte[] compressed = PayloadCodec.compress(raw);

        assertThatThrownBy(() -> PayloadCodec.decompress(compressed, 512))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exceeded maximum");
    }

    @Test
    @DisplayName("Given invalid maxBytes or corrupt GZIP bytes - when decompressing - then fails explicitly")
    void testRejectsInvalidArgsAndCorruptData() {
        byte[] invalid = new byte[] {1, 2, 3, 4};

        assertThatThrownBy(() -> PayloadCodec.decompress(invalid, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PayloadCodec.decompress(invalid))
            .isInstanceOf(UncheckedIOException.class);
    }
}
