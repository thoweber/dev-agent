package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.ProcessResult;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import io.quarkus.test.junit.main.LaunchResult;
import io.quarkus.test.junit.main.QuarkusMainIntegrationTest;
import io.quarkus.test.junit.main.QuarkusMainLauncher;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static guru.thomasweber.devagent.testutil.CliOutputAssert.assertThatCli;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Level 3 Native Binary & Subprocess CLI integration test suite.
 * Executes against the compiled Mandrel native binary when built with -Dnative,
 * asserting p90 cold boot latency (&lt;50ms default SLA) and AOT reflection safety.
 */
@QuarkusMainIntegrationTest
class NativeDevAgentIT extends DevAgentIT {

    private static final Logger LOG = Logger.getLogger(NativeDevAgentIT.class);
    private static final long DEFAULT_NATIVE_COLD_BOOT_SLA_MS = 50L;
    private static final int LATENCY_SAMPLE_COUNT = 10;
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);

    @Test
    @DisplayName("Given compiled native binary - when querying version - then p90 latency satisfies SLA")
    void testNativeColdStartSla(QuarkusMainLauncher launcher) {
        CliProbe probe = runProbe(launcher, "--version");

        assertThatCli(probe.exitCode(), probe.output())
            .isSuccess()
            .containsAnsiFree("dev-agent 1.0.0-SNAPSHOT");

        verifyColdStartSlaIfEnforced("--version", probe.p90DurationMs());
    }

    @Test
    @DisplayName("Given compiled native binary - when querying status --json - then p90 completes within SLA with valid JSON")
    void testNativeStatusJsonColdStartSla(QuarkusMainLauncher launcher) {
        CliProbe probe = runProbe(launcher, "status", "--json");

        assertThat(probe.exitCode()).isZero();
        assertThat(probe.output()).contains("\"activeTasks\"");

        verifyColdStartSlaIfEnforced("status --json", probe.p90DurationMs());
    }

    private record CliProbe(int exitCode, String output, long p90DurationMs) {
    }

    private static CliProbe runProbe(QuarkusMainLauncher launcher, String... args) {
        String nativeImagePath = System.getProperty("native.image.path", "");
        if (isNativeMode() && !nativeImagePath.isBlank() && Files.isExecutable(Path.of(nativeImagePath))) {
            List<String> command = new ArrayList<>();
            command.add(nativeImagePath);
            command.addAll(List.of(args));
            SubprocessExecutor executor = new SubprocessExecutor();
            Path workingDir = Path.of("").toAbsolutePath();
            long[] samples = new long[LATENCY_SAMPLE_COUNT];
            ProcessResult lastResult = null;
            for (int i = 0; i < LATENCY_SAMPLE_COUNT; i++) {
                // Measure direct binary execution without QuarkusMainLauncher's forced target/quarkus.log overhead
                long start = System.nanoTime();
                ProcessResult result = executor.execute(command, workingDir, PROBE_TIMEOUT);
                samples[i] = (System.nanoTime() - start) / 1_000_000L;
                if (result.timedOut()) {
                    throw new IllegalStateException("Native binary timed out executing: " + String.join(" ", command));
                }
                assertThat(result.exitCode())
                    .as("Native binary iteration %d failed for %s: %s", i, String.join(" ", command), result.stdErr())
                    .isZero();
                lastResult = result;
            }
            long[] sorted = samples.clone();
            Arrays.sort(sorted);
            long p90 = percentile(sorted, 90);
            long median = percentile(sorted, 50);
            LOG.infof(
                "Native '%s' latency (n=%d): cold=%d ms, min=%d ms, p50=%d ms, p90=%d ms, max=%d ms",
                String.join(" ", args), LATENCY_SAMPLE_COUNT, samples[0], sorted[0], median, p90, sorted[sorted.length - 1]
            );
            String combinedOutput = lastResult.stdOut() + lastResult.stdErr();
            return new CliProbe(lastResult.exitCode(), combinedOutput, p90);
        }
        long start = System.nanoTime();
        LaunchResult result = launcher.launch(args);
        long durationMs = (System.nanoTime() - start) / 1_000_000L;
        return new CliProbe(result.exitCode(), result.getOutput(), durationMs);
    }

    static long percentile(long[] sortedValues, int percentile) {
        int rank = (int) Math.ceil((percentile / 100.0) * sortedValues.length) - 1;
        int index = Math.max(0, Math.min(sortedValues.length - 1, rank));
        return sortedValues[index];
    }

    private static boolean isNativeMode() {
        String packageType = System.getProperty("quarkus.package.type", "");
        return "native".equalsIgnoreCase(packageType) || Boolean.getBoolean("quarkus.native");
    }

    private static long resolveSlaThresholdMs() {
        return Long.getLong("native.cold-start-sla-ms", DEFAULT_NATIVE_COLD_BOOT_SLA_MS);
    }

    private static void verifyColdStartSlaIfEnforced(String command, long durationMs) {
        if (!isNativeMode()) {
            return;
        }
        long slaMs = resolveSlaThresholdMs();
        boolean enforceSla = Boolean.parseBoolean(System.getProperty("native.enforce-cold-start-sla", "true"));
        if (enforceSla) {
            assertThat(durationMs)
                .as("Native binary '%s' p90 cold start must be under %d ms according to SLA", command, slaMs)
                .isLessThanOrEqualTo(slaMs);
        } else if (durationMs > slaMs) {
            LOG.warnf("Deferred native cold-start SLA exceeded for '%s': p90=%d ms > %d ms", command, durationMs, slaMs);
        }
    }

    @Test
    @DisplayName("Given compiled CLI binary - when requesting worker --help - then exposes --offline flag cleanly")
    void testNativeWorkerHelpExposesOfflineFlag(QuarkusMainLauncher launcher) {
        LaunchResult result = launcher.launch("worker", "--help");

        assertThat(result.exitCode()).isZero();
        assertThat(result.getOutput()).contains("--offline");
    }

    @Test
    @DisplayName("Given compiled CLI binary - when requesting plan --help - then exposes --offline and --yes flags cleanly")
    void testNativePlanHelpExposesOfflineFlag(QuarkusMainLauncher launcher) {
        LaunchResult result = launcher.launch("plan", "--help");

        assertThat(result.exitCode()).isZero();
        assertThat(result.getOutput()).contains("--offline", "--yes");
    }

    @ParameterizedTest
    @CsvSource({
        "rest-panache, 01-quarkus-panache-invariants.md",
        "reactive-messaging, 01-reactive-messaging-invariants.md",
        "fullstack-angular, 01-angular-standalone-signals.md",
        "modulith, 01-modulith-package-boundaries.md"
    })
    @DisplayName("Given compiled native binary - when running init for each archetype - then extracts bundled harness-templates resources")
    void testNativeInitFromBundledHarnessTemplates(String archetype, String expectedRule, QuarkusMainLauncher launcher, @TempDir Path tempDir) {
        LaunchResult result = launcher.launch("init", "--dir=" + tempDir, "--type=" + archetype);

        assertThat(result.exitCode()).isZero();
        assertThat(Files.exists(tempDir.resolve(".agents/dev-agent.yaml"))).isTrue();
        assertThat(Files.exists(tempDir.resolve(".agents/rules/" + expectedRule))).isTrue();
    }

    @Test
    @DisplayName("Given compiled native binary - when querying doctor --json - then exits 0 and emits valid diagnostic JSON report")
    void testNativeDoctorJsonEmitsReport(QuarkusMainLauncher launcher, @TempDir Path tempDir) throws IOException {
        Path mvnw = Files.writeString(tempDir.resolve("mvnw"), "#!/bin/sh\necho 'Apache Maven 3.9.9'\n");
        mvnw.toFile().setExecutable(true);
        LaunchResult result = launcher.launch("doctor", "--dir=" + tempDir, "--json");

        assertThat(result.exitCode()).isZero();
        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        JsonNode root = mapper.readTree(result.getOutput().strip());
        assertThat(root.path("healthy").asBoolean()).isTrue();
        assertThat(root.path("fixRequested").asBoolean()).isFalse();
        assertThat(root.path("checks")).isNotEmpty();
        List<String> checkNames = new ArrayList<>();
        root.path("checks").forEach(node -> checkNames.add(node.path("name").asText()));
        assertThat(checkNames).contains("git", "java", "maven", "worktrees", "database");
    }
}
