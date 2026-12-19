package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.workspace.SanitizedOutput;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static java.util.Objects.isNull;

/**
 * Compressed LOB companion entity storing oversized {@link SanitizedOutput} payloads outside
 * inline {@code step_audits} rows to keep H2 MVStore pages compact (ADR-008, ADR-012).
 */
@Entity
@Table(name = "step_audit_payloads", indexes = {
    @Index(name = "idx_payload_created_at", columnList = "created_at")
})
@RegisterForReflection
public class StepAuditPayloadEntity extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "step_audit_id", nullable = false, unique = true)
    @OnDelete(action = OnDeleteAction.CASCADE)
    public StepAuditEntity stepAudit;

    @Column(name = "codec", nullable = false, length = 16)
    public String codec = PayloadCodec.CODEC_GZIP;

    @Column(name = "input_blob", columnDefinition = "BYTEA")
    public byte @Nullable [] inputBlob;

    @Column(name = "output_blob", columnDefinition = "BYTEA")
    public byte @Nullable [] outputBlob;

    @Column(name = "input_uncompressed_bytes", nullable = false)
    public long inputUncompressedBytes;

    @Column(name = "output_uncompressed_bytes", nullable = false)
    public long outputUncompressedBytes;

    @Column(name = "uncompressed_bytes", nullable = false)
    public long uncompressedBytes;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    public void setCompressedInput(SanitizedOutput input) {
        String value = input.value();
        this.codec = PayloadCodec.CODEC_GZIP;
        this.inputBlob = PayloadCodec.compress(value);
        this.inputUncompressedBytes = value.getBytes(StandardCharsets.UTF_8).length;
        this.uncompressedBytes = this.inputUncompressedBytes + this.outputUncompressedBytes;
    }

    public void setCompressedOutput(SanitizedOutput output) {
        String value = output.value();
        this.codec = PayloadCodec.CODEC_GZIP;
        this.outputBlob = PayloadCodec.compress(value);
        this.outputUncompressedBytes = value.getBytes(StandardCharsets.UTF_8).length;
        this.uncompressedBytes = this.inputUncompressedBytes + this.outputUncompressedBytes;
    }

    public String decompressInput() {
        byte[] bytes = this.inputBlob;
        if (isNull(bytes) || bytes.length == 0) {
            return "";
        }
        return PayloadCodec.decompress(bytes);
    }

    public String decompressOutput() {
        byte[] bytes = this.outputBlob;
        if (isNull(bytes) || bytes.length == 0) {
            return "";
        }
        return PayloadCodec.decompress(bytes);
    }

    public static Optional<StepAuditPayloadEntity> findByStepAuditId(Long stepAuditId) {
        return Optional.ofNullable(find("stepAudit.id", stepAuditId).firstResult());
    }

    public static List<StepAuditPayloadEntity> findByStepAuditIds(List<Long> stepAuditIds) {
        if (stepAuditIds.isEmpty()) {
            return List.of();
        }
        return list("stepAudit.id in ?1", stepAuditIds);
    }

    public static long countOlderThan(Instant cutoff) {
        return count("createdAt < ?1", cutoff);
    }

    public static long deleteOlderThan(Instant cutoff) {
        return delete("createdAt < ?1", cutoff);
    }
}
