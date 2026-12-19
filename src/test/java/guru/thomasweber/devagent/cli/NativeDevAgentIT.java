package guru.thomasweber.devagent.cli;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static guru.thomasweber.devagent.testutil.CliOutputAssert.assertThatCli;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Level 3 Native Binary & Subprocess CLI integration test suite.
 * Executes against the compiled Mandrel native binary when built with -Dnative,
 * asserting cold boot latency (&lt;50ms) and AOT reflection safety.
 */
@QuarkusMainIntegrationTest
class NativeDevAgentIT extends DevAgentIT {

    private static final Logger LOG = Logger.getLogger(NativeDevAgentIT.class);
    private static final long NATIVE_COLD_BOOT_SLA_MS = 50L;

    @Test
    @DisplayName("Given compiled native binary - when querying version - then cold start latency satisfies SLA")
    void testNativeColdStartSla(QuarkusMainLauncher launcher) throws Exception {
        CliProbe probe = runProbe(launcher, "--version");

        assertThatCli(probe.exitCode(), probe.output())
            .isSuccess()
            .containsAnsiFree("dev-agent 1.0.0-SNAPSHOT");

        verifyColdStartSlaIfEnforced("--version", probe.durationMs());
    }

    @Test
    @DisplayName("Given compiled native binary - when querying status --json - then completes under 50ms SLA with valid JSON")
    void testNativeStatusJsonColdStartSla(QuarkusMainLauncher launcher) throws Exception {
        CliProbe probe = runProbe(launcher, "status", "--json");

        assertThat(probe.exitCode()).isZero();
        assertThat(probe.output()).contains("\"activeTasks\"");

        verifyColdStartSlaIfEnforced("status --json", probe.durationMs());
    }

    private record CliProbe(int exitCode, String output, long durationMs) {
    }

    private static CliProbe runProbe(QuarkusMainLauncher launcher, String... args) throws IOException, InterruptedException {
        String nativeImagePath = System.getProperty("native.image.path", "");
        if (isNativeMode() && !nativeImagePath.isBlank() && Files.isExecutable(Path.of(nativeImagePath))) {
            List<String> command = new ArrayList<>();
            command.add(nativeImagePath);
            command.addAll(List.of(args));
            // Measure direct binary execution without QuarkusMainLauncher's forced target/quarkus.log overhead
            long start = System.nanoTime();
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(5, TimeUnit.SECONDS);
            long durationMs = (System.nanoTime() - start) / 1_000_000L;
            if (!finished) {
                process.destroyForcibly();
                throw new IllegalStateException("Native binary timed out executing: " + String.join(" ", command));
            }
            return new CliProbe(process.exitValue(), output, durationMs);
        }
        long start = System.nanoTime();
        LaunchResult result = launcher.launch(args);
        long durationMs = (System.nanoTime() - start) / 1_000_000L;
        return new CliProbe(result.exitCode(), result.getOutput(), durationMs);
    }

    private static boolean isNativeMode() {
        String packageType = System.getProperty("quarkus.package.type", "");
        return "native".equalsIgnoreCase(packageType) || Boolean.getBoolean("quarkus.native");
    }

    private static void verifyColdStartSlaIfEnforced(String command, long durationMs) {
        if (!isNativeMode()) {
            return;
        }
        boolean enforceSla = Boolean.parseBoolean(System.getProperty("native.enforce-cold-start-sla", "true"));
        if (enforceSla) {
            assertThat(durationMs)
                .as("Native binary '%s' cold start must be under %d ms according to SLA", command, NATIVE_COLD_BOOT_SLA_MS)
                .isLessThanOrEqualTo(NATIVE_COLD_BOOT_SLA_MS);
        } else if (durationMs > NATIVE_COLD_BOOT_SLA_MS) {
            LOG.warnf("Deferred native cold-start SLA exceeded for '%s': %d ms > %d ms", command, durationMs, NATIVE_COLD_BOOT_SLA_MS);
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
        assertThat(result.getOutput().strip())
            .startsWith("{")
            .endsWith("}")
            .contains("\"healthy\":true", "\"checks\"", "\"worktrees\"", "\"database\"");
    }
}
