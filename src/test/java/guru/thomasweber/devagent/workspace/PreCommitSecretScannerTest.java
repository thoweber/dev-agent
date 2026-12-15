package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.SecretScanFinding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PreCommitSecretScannerTest {

    private final PreCommitSecretScanner scanner = new PreCommitSecretScanner(new SecretRedactionFilter());

    @Test
    @DisplayName("Given unified diff with curated secret and high-entropy token - when scanned - then flags both without leaking raw secrets")
    void givenSecretAndHighEntropyDiff_whenScanned_thenFlagsWithoutLeakingRawValues() {
        String githubToken = "ghp_1234567890abcdefghijklmnopqrstuvwxyz1234";
        String highEntropy = "Q9xK4mP8vR2tY7wZ1nB6cF3hJ5kL0pS9aD4gU8eI2oM";
        String diff = """
            diff --git a/src/main/resources/application.properties b/src/main/resources/application.properties
            --- a/src/main/resources/application.properties
            +++ b/src/main/resources/application.properties
            @@ -1,2 +1,4 @@
             quarkus.application.name=demo
            +github.pat=%s
            +webhook.signing=%s
            -old.removed=ghp_oldRemovedShouldNotBeFlagged1234567890123456
            """.formatted(githubToken, highEntropy);

        List<SecretScanFinding> findings = scanner.scanDiff(diff);

        assertThat(findings).hasSize(2);
        assertThat(findings.get(0).lineNumber()).isEqualTo(2);
        assertThat(findings.get(0).ruleName()).isEqualTo("CURATED_SECRET_PATTERN");
        assertThat(findings.get(1).lineNumber()).isEqualTo(3);
        assertThat(findings.get(1).ruleName()).isEqualTo("HIGH_ENTROPY_TOKEN");
        assertThat(findings).allSatisfy(finding -> {
            assertThat(finding.filePath()).isEqualTo("src/main/resources/application.properties");
            assertThat(finding.redactionNotice()).doesNotContain(githubToken).doesNotContain(highEntropy);
        });
    }

    @Test
    @DisplayName("Given mixed-character token below 4.5 Shannon entropy - when scanned - then produces zero findings")
    void givenLowEntropyMixedToken_whenScanned_thenProducesZeroFindings() {
        String lowEntropyToken = "Ab1Ab1Ab1Ab1Ab1Ab1Ab1";
        String diff = """
            diff --git a/src/main/resources/application.properties b/src/main/resources/application.properties
            --- a/src/main/resources/application.properties
            +++ b/src/main/resources/application.properties
            @@ -1,0 +1,1 @@
            +custom.value=%s
            """.formatted(lowEntropyToken);

        assertThat(PreCommitSecretScanner.shannonEntropy(lowEntropyToken)).isLessThan(4.5);
        assertThat(scanner.scanDiff(diff)).isEmpty();
    }

    @Test
    @DisplayName("Given clean Java source diff with imports, UUIDs, and normal identifiers - when scanned - then produces zero false positives")
    void givenCleanJavaDiff_whenScanned_thenZeroFalsePositives() {
        String diff = """
            diff --git a/src/main/java/DemoService.java b/src/main/java/DemoService.java
            --- a/src/main/java/DemoService.java
            +++ b/src/main/java/DemoService.java
            @@ -1,0 +1,8 @@
            +package sample;
            +import sample.Helper;
            +public class DemoService {
            +    private static final String ID = "550e8400-e29b-41d4-a716-446655440000";
            +    private static final String SHA = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
            +    private static final String LONG_LOWER = "aaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            +    public String greet() { return "hello-world"; }
            +}
            """;

        assertThat(scanner.scanDiff(diff)).isEmpty();
        assertThat(scanner.scanDiff(null)).isEmpty();
        assertThat(scanner.scanDiff("   ")).isEmpty();
        assertThat(PreCommitSecretScanner.shannonEntropy(null)).isZero();
        assertThat(PreCommitSecretScanner.shannonEntropy("")).isZero();
        assertThat(PreCommitSecretScanner.shannonEntropy("aaaa")).isZero();
    }

    @Test
    @DisplayName("Given default constructor and edge diff headers - when scanned - then handles gracefully")
    void givenDefaultConstructorAndEdgeHeaders_whenScanned_thenHandlesGracefully() {
        PreCommitSecretScanner defaultScanner = new PreCommitSecretScanner();
        String secret = "ghp_1234567890abcdefghijklmnopqrstuvwxyz1234";
        String diff = " context before hunk\n+++\n+++   \n+++ config.yml\n+token=" + secret + "\n";

        List<SecretScanFinding> findings = defaultScanner.scanDiff(diff);
        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.filePath()).isEqualTo("config.yml");
            assertThat(f.lineNumber()).isEqualTo(1);
        });
    }
}
