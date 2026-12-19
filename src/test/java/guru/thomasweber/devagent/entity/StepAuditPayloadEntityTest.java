package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepAuditPayloadEntityTest {

    @Test
    @DisplayName("Given null or empty compressed blobs - when decompressing - then returns empty string")
    void testEmptyAndNullBlobsReturnEmptyString() {
        StepAuditPayloadEntity entity = new StepAuditPayloadEntity();

        assertThat(entity.decompressInput()).isEmpty();
        assertThat(entity.decompressOutput()).isEmpty();

        entity.inputBlob = new byte[0];
        entity.outputBlob = new byte[0];
        assertThat(entity.decompressInput()).isEmpty();
        assertThat(entity.decompressOutput()).isEmpty();
    }

    @Test
    @DisplayName("Given compressed input and output - when set independently - then tracks per-column and total uncompressed bytes without corrupting sibling")
    void testIndependentPerColumnUncompressedByteTracking() {
        SecretRedactionFilter filter = new SecretRedactionFilter();
        StepAuditPayloadEntity entity = new StepAuditPayloadEntity();
        String inputText = "input-payload-äöü";
        String outputText = "output-payload-long-".repeat(10);

        entity.setCompressedInput(SanitizedOutput.of(inputText, filter));
        long expectedInputBytes = inputText.getBytes(StandardCharsets.UTF_8).length;
        assertThat(entity.codec).isEqualTo(PayloadCodec.CODEC_GZIP);
        assertThat(entity.inputUncompressedBytes).isEqualTo(expectedInputBytes);
        assertThat(entity.outputUncompressedBytes).isZero();
        assertThat(entity.uncompressedBytes).isEqualTo(expectedInputBytes);

        entity.setCompressedOutput(SanitizedOutput.of(outputText, filter));
        long expectedOutputBytes = outputText.getBytes(StandardCharsets.UTF_8).length;
        assertThat(entity.outputUncompressedBytes).isEqualTo(expectedOutputBytes);
        assertThat(entity.uncompressedBytes).isEqualTo(expectedInputBytes + expectedOutputBytes);
        assertThat(entity.decompressInput()).isEqualTo(inputText);
        assertThat(entity.decompressOutput()).isEqualTo(outputText);
    }

    @Test
    @DisplayName("Given empty step ID list - when finding payloads by IDs - then returns empty list without querying")
    void testFindByStepAuditIdsEmptyShortCircuits() {
        assertThat(StepAuditPayloadEntity.findByStepAuditIds(List.of())).isEmpty();
    }

    @Test
    @DisplayName("Given uninitialized Panache runtime - when invoking active-record query helpers - then fails explicitly")
    void testActiveRecordHelpersWithoutPanache() {
        Instant cutoff = Instant.EPOCH;
        List<Long> stepIds = List.of(1L);
        assertThatThrownBy(() -> StepAuditPayloadEntity.findByStepAuditId(1L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> StepAuditPayloadEntity.findByStepAuditIds(stepIds)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> StepAuditPayloadEntity.countOlderThan(cutoff)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> StepAuditPayloadEntity.deleteOlderThan(cutoff)).isInstanceOf(IllegalStateException.class);
    }
}
