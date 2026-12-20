package guru.thomasweber.devagent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class FastPathDetectorTest {

    @Test
    @DisplayName("Given empty arguments or root flags - when classifying - then treats as database-free fast path")
    void testRootAndHelpVersionFlags() {
        assertThat(FastPathDetector.isDatabaseFreeCommand()).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("--version")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-V")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("--help")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-h")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("worker", "--help")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("plan", "--help")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-Dquarkus.profile=dev", "--version")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-vv", "-d", "/tmp/repo")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "logs", "metrics", "init", "doctor"})
    @DisplayName("Given read-only or diagnostic subcommand - when classifying - then enables database-free fast path")
    void testReadOnlySubcommandsAreFastPath(String subcommand) {
        assertThat(FastPathDetector.isDatabaseFreeCommand(subcommand)).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("--dir=/tmp/repo", subcommand, "--json")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-d", "/tmp/repo", subcommand)).isTrue();
    }

    @Test
    @DisplayName("Given doctor with --fix or --fix=true - when classifying - then keeps database active while --fix=false stays fast path")
    void testDoctorFixUsesDatabase() {
        assertThat(FastPathDetector.isDatabaseFreeCommand("doctor", "--fix")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("doctor", "--fix=true")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("doctor", "--FIX=TRUE")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("doctor", "--fix=false")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-d", "/tmp/repo", "doctor", "--fix", "--json")).isFalse();
    }

    @Test
    @DisplayName("Given end-of-options delimiter -- - when help or version token follows - then stops flag detection")
    void testStopsFlagDetectionAfterDoubleDash() {
        assertThat(FastPathDetector.isDatabaseFreeCommand("feature", "--", "--help")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("--", "--version")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("feature", "--help")).isTrue();
        assertThat(FastPathDetector.isDatabaseFreeCommand("doctor", "@fix.args")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"feature", "worker", "resume", "abort", "plan"})
    @DisplayName("Given stateful subcommand - when classifying - then keeps database active")
    void testStatefulSubcommandsUseDatabase(String subcommand) {
        assertThat(FastPathDetector.isDatabaseFreeCommand(subcommand, "TASK-1")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("-d", "/tmp/repo", subcommand)).isFalse();
    }

    @Test
    @DisplayName("Given --dir value matching a fast-path subcommand name - when classifying - then skips option value properly")
    void testSkipsDirectoryOptionValue() {
        assertThat(FastPathDetector.isDatabaseFreeCommand("-d", "status", "feature", "Add X")).isFalse();
        assertThat(FastPathDetector.isDatabaseFreeCommand("--dir", "--version", "feature", "Add X")).isFalse();
    }
}
