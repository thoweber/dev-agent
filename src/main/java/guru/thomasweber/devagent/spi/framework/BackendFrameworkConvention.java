package guru.thomasweber.devagent.spi.framework;

import guru.thomasweber.devagent.model.ErrorProneSpec;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Axis 2 SPI: Backend framework conventions, baseline invariants, and flags.
 */
public interface BackendFrameworkConvention {

    int priority();

    boolean isApplicable(Path projectRoot);

    String getFrameworkName();

    String getPersonaInstructions();

    List<String> getBaselineInvariants();

    List<String> getTestExecutionFlags();

    List<String> getOpenApiExportFlags(Path targetDir);

    default Optional<ErrorProneSpec> getErrorProneSpec(String versionOverride) {
        return Optional.empty();
    }
}
