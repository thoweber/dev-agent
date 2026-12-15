package guru.thomasweber.devagent.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import guru.thomasweber.devagent.DevAgentCommand;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InitCommandTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given init command with default type - when executed - then scaffolds rest-panache archetype")
    void testInitDefaultArchetype() {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir.toString());

        assertThat(exitCode).isZero();
        assertThat(tempDir.resolve(".agents")).isDirectory();
        assertThat(tempDir.resolve(".agents/dev-agent.yaml")).isRegularFile();
        assertThat(tempDir.resolve(".agents/rules")).isDirectory();
        assertThat(tempDir.resolve(".agents/dev-agent.yaml")).content().contains("max-concurrent-workers: 2");
        assertThat(command.getDir()).isEqualTo(tempDir.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"reactive-messaging", "fullstack-angular", "modulith"})
    @DisplayName("Given init command with archetype profile - then scaffolds matching configuration")
    void testInitArchetypes(String archetypeId) throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "--type=" + archetypeId, "--force");

        assertThat(exitCode).isZero();
        Path yamlPath = tempDir.resolve(".agents/dev-agent.yaml");
        assertThat(yamlPath).isRegularFile();
        String content = Files.readString(yamlPath);
        assertThat(content).contains(archetypeId);
    }

    @Test
    @DisplayName("Given existing configuration with different archetype - when executed without force - then rejects change")
    void testInitExistingArchetypeMismatchWithoutForce() throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter err = new StringWriter();
        cmd.setErr(new PrintWriter(err));

        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit1).isZero();

        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=reactive-messaging");
        assertThat(exit2).isEqualTo(1);
        assertThat(err.toString()).contains("Workspace already initialized with different archetype. Use --force to overwrite.");

        Path yamlPath = tempDir.resolve(".agents/dev-agent.yaml");
        String content = Files.readString(yamlPath);
        assertThat(content).contains("rest-panache").doesNotContain("reactive-messaging");
    }

    @Test
    @DisplayName("Given existing configuration with different archetype - when executed with force - cleans obsolete rules and switches archetype")
    void testInitExistingArchetypeMismatchWithForceCleansObsoleteRules() throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit1).isZero();
        assertThat(tempDir.resolve(".agents/rules/01-quarkus-panache-invariants.md")).exists();

        // Create a user-authored custom rule
        Path userRule = tempDir.resolve(".agents/rules/99-custom-user-rule.md");
        Files.writeString(userRule, "# Custom User Rule");

        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=reactive-messaging", "--force");
        assertThat(exit2).isZero();

        // Managed rest-panache rules should be deleted
        assertThat(tempDir.resolve(".agents/rules/01-quarkus-panache-invariants.md")).doesNotExist();
        assertThat(tempDir.resolve(".agents/rules/02-rest-validation-rules.md")).doesNotExist();

        // New reactive-messaging rules should be created
        assertThat(tempDir.resolve(".agents/rules/01-reactive-messaging-invariants.md")).exists();

        // User-authored rule MUST be preserved
        assertThat(userRule).exists();
    }

    @Test
    @DisplayName("Given existing configuration with same archetype - when executed without force - succeeds idempotently")
    void testInitExistingArchetypeSameWithoutForce() throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit1).isZero();

        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit2).isZero();

        Path yamlPath = tempDir.resolve(".agents/dev-agent.yaml");
        String content = Files.readString(yamlPath);
        assertThat(content).contains("rest-panache");
    }

    @Test
    @DisplayName("Given existing configuration - when executed with force - then overwrites archetype")
    void testInitExistingArchetypeWithForce() throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit1).isZero();

        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=reactive-messaging", "--force");
        assertThat(exit2).isZero();

        Path yamlPath = tempDir.resolve(".agents/dev-agent.yaml");
        String content = Files.readString(yamlPath);
        assertThat(content).contains("reactive-messaging");
    }

    @Test
    @DisplayName("Given symbolic link at yamlPath - when init executes - then rejects writing with SecurityException")
    void testInitRejectsSymbolicLink() throws Exception {
        Path agentsDir = tempDir.resolve(".agents");
        Files.createDirectories(agentsDir);
        Path targetFile = tempDir.resolve("target.yaml");
        Files.writeString(targetFile, "dummy");
        Path symlinkYaml = agentsDir.resolve("dev-agent.yaml");
        Files.createSymbolicLink(symlinkYaml, targetFile);

        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);
        cmd.parseArgs("--dir=" + tempDir.toString(), "--force");

        assertThatThrownBy(command::run)
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("Refusing to write through symbolic link");

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "--force");
        assertThat(exitCode).isNotZero();
    }

    @Test
    @DisplayName("Given ArchetypeType enum - when queried - returns expected properties")
    void testArchetypeTypeEnum() {
        assertThat(ArchetypeType.REST_PANACHE.getId()).isEqualTo("rest-panache");
        assertThat(ArchetypeType.REACTIVE_MESSAGING.getId()).isEqualTo("reactive-messaging");
        assertThat(ArchetypeType.FULLSTACK_ANGULAR.getId()).isEqualTo("fullstack-angular");
        assertThat(ArchetypeType.MODULITH.getId()).isEqualTo("modulith");

        assertThat(ArchetypeType.fromString(null)).isEqualTo(ArchetypeType.REST_PANACHE);
        assertThat(ArchetypeType.fromString("   ")).isEqualTo(ArchetypeType.REST_PANACHE);
        assertThat(ArchetypeType.fromString("modulith")).isEqualTo(ArchetypeType.MODULITH);
        assertThat(ArchetypeType.fromString("MODULITH")).isEqualTo(ArchetypeType.MODULITH);
    }

    @Test
    @DisplayName("Given root dev-agent command with --dir - when init subcommand runs - then inherits workspace dir")
    void testInitInheritsDirFromRoot() {
        DevAgentCommand root = new DevAgentCommand();
        CommandLine cmd = new CommandLine(root, JacksonTestFixture.cliCommandFactory());

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "init");

        assertThat(exitCode).isZero();
        assertThat(tempDir.resolve(".agents/dev-agent.yaml")).isRegularFile();
    }

    @Test
    @DisplayName("Given init command with invalid type - when executed - then returns non-zero error")
    void testInitInvalidType() {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter err = new StringWriter();
        cmd.setErr(new PrintWriter(err));

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "--type=unknown-archetype");

        assertThat(exitCode).isNotZero();
    }

    @Test
    @DisplayName("Given subdirectory within existing repo - when init executed with --dir - scaffolds strictly within subdirectory")
    void testInitSubdirectoryWithinRepo() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Path subDir = Files.createDirectories(tempDir.resolve("sub-module"));

        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exitCode = cmd.execute("--dir=" + subDir.toString());

        assertThat(exitCode).isZero();
        assertThat(subDir.resolve(".agents/dev-agent.yaml")).isRegularFile();
        assertThat(tempDir.resolve(".agents")).doesNotExist();
    }

    @Test
    @DisplayName("Given direct call to run() - executes successfully")
    void testInitDirectRun() {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);
        cmd.parseArgs("--dir=" + tempDir.toString());

        command.run();

        assertThat(tempDir.resolve(".agents/dev-agent.yaml")).isRegularFile();
    }

    @Test
    @DisplayName("Given existing rule file - when init run without force - does not overwrite existing rule")
    void testInitExistingRuleNotOverwrittenWithoutForce() throws Exception {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit1).isZero();

        Path rulePath = tempDir.resolve(".agents/rules/01-quarkus-panache-invariants.md");
        Files.writeString(rulePath, "# Custom Edited Rule");

        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=rest-panache");
        assertThat(exit2).isZero();
        assertThat(Files.readString(rulePath)).isEqualTo("# Custom Edited Rule");
    }

    @Test
    @DisplayName("Given archetype switch with force - cleans obsolete rules across all archetypes")
    void testInitArchetypeSwitchCleansAllArchetypes() {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        // Switch to fullstack-angular with force
        int exit1 = cmd.execute("--dir=" + tempDir.toString(), "--type=fullstack-angular", "--force");
        assertThat(exit1).isZero();
        assertThat(tempDir.resolve(".agents/rules/01-angular-standalone-signals.md")).exists();

        // Switch to modulith with force
        int exit2 = cmd.execute("--dir=" + tempDir.toString(), "--type=modulith", "--force");
        assertThat(exit2).isZero();
        assertThat(tempDir.resolve(".agents/rules/01-modulith-package-boundaries.md")).exists();
        assertThat(tempDir.resolve(".agents/rules/01-angular-standalone-signals.md")).doesNotExist();
    }

    @Test
    @DisplayName("Given init command - when executed - then scaffolds notifications and isolation defaults in dev-agent.yaml")
    void testInitScaffoldsNotificationsAndIsolation() throws IOException {
        InitCommand command = new InitCommand();
        CommandLine cmd = new CommandLine(command);

        int exitCode = cmd.execute("--dir=" + tempDir);

        assertThat(exitCode).isZero();
        String yaml = Files.readString(tempDir.resolve(".agents/dev-agent.yaml"));
        assertThat(yaml).contains(
            "workspace:",
            "build:",
            "contract:",
            "knowledge:",
            "isolation:",
            "delivery:",
            "budget:",
            "notifications:",
            "desktop-enabled: true",
            "on-success: true",
            "on-failure: true",
            "max-concurrent-workers: 2"
        );
        DevAgentConfig loaded = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        assertThat(loaded.maxConcurrentWorkers()).isEqualTo(2);
        assertThat(loaded.delivery().coderabbit().pollTimeout()).isEqualTo("10m");
    }
}
