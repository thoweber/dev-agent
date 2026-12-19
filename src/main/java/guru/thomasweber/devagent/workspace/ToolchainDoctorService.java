package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.DoctorCheckResult;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Probes host toolchain readiness ({@code git}, {@code java}, {@code mvnw}/{@code mvn},
 * optional {@code bwrap}) strictly via {@link SubprocessExecutor}.
 */
@ApplicationScoped
@RegisterForReflection
public class ToolchainDoctorService {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);
    private static final String VERSION_FLAG = "--version";

    private final SubprocessExecutor subprocessExecutor;

    @Inject
    public ToolchainDoctorService(SubprocessExecutor subprocessExecutor) {
        this.subprocessExecutor = subprocessExecutor;
    }

    public List<DoctorCheckResult> checkToolchain(Path repoRoot) {
        List<DoctorCheckResult> results = new ArrayList<>();
        results.add(probeRequired(repoRoot, "git", List.of("git", VERSION_FLAG)));
        results.add(probeRequired(repoRoot, "java", List.of("java", "-version")));
        results.add(probeMaven(repoRoot));
        results.add(probeOptional(repoRoot, "bwrap", List.of("bwrap", VERSION_FLAG), "Bubblewrap sandbox unavailable (optional)"));
        return List.copyOf(results);
    }

    private DoctorCheckResult probeMaven(Path repoRoot) {
        Path wrapper = repoRoot.resolve("mvnw");
        if (Files.exists(wrapper, LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(wrapper, LinkOption.NOFOLLOW_LINKS)) {
            return probeRequired(repoRoot, "maven", List.of(wrapper.toAbsolutePath().toString(), VERSION_FLAG));
        }
        return probeRequired(repoRoot, "maven", List.of("mvn", VERSION_FLAG));
    }

    private DoctorCheckResult probeRequired(Path repoRoot, String name, List<String> command) {
        ProcessResult result = executeSafely(repoRoot, command);
        if (result.isSuccess()) {
            return DoctorCheckResult.ok(name, firstLine(result));
        }
        return DoctorCheckResult.fail(name, "Missing or failing command: " + String.join(" ", command));
    }

    private DoctorCheckResult probeOptional(Path repoRoot, String name, List<String> command, String missingDetail) {
        ProcessResult result = executeSafely(repoRoot, command);
        if (result.isSuccess()) {
            return DoctorCheckResult.ok(name, firstLine(result));
        }
        return DoctorCheckResult.warn(name, missingDetail);
    }

    private ProcessResult executeSafely(Path repoRoot, List<String> command) {
        try {
            return subprocessExecutor.execute(command, repoRoot, PROBE_TIMEOUT);
        } catch (RuntimeException _) {
            return ProcessResult.builder()
                .exitCode(127)
                .stdOut("")
                .stdErr("Command execution failed")
                .timedOut(false)
                .truncated(false)
                .build();
        }
    }

    private static String firstLine(ProcessResult result) {
        String output = result.stdOut().isBlank() ? result.stdErr() : result.stdOut();
        String trimmed = output.strip();
        if (trimmed.isEmpty()) {
            return "available";
        }
        int newline = trimmed.indexOf('\n');
        return newline >= 0 ? trimmed.substring(0, newline).strip() : trimmed;
    }
}
