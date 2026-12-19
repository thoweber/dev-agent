package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.RepoPath;
import guru.thomasweber.devagent.workspace.WorkspaceJailValidator;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.Callable;

@Dependent
@Unremovable
@Command(
    name = "init",
    description = "Inspects the workspace and initializes declarative .agents configuration",
    mixinStandardHelpOptions = true
)
public class InitCommand extends BaseAgentCommand implements Callable<Integer> {

    private static final String RULE_QUARKUS_PANACHE = "01-quarkus-panache-invariants.md";
    private static final String RULE_REST_VALIDATION = "02-rest-validation-rules.md";
    private static final String RULE_REACTIVE_MESSAGING = "01-reactive-messaging-invariants.md";
    private static final String RULE_ANGULAR_SIGNALS = "01-angular-standalone-signals.md";
    private static final String RULE_CONTRACT_SYNC = "02-contract-sync.md";
    private static final String RULE_MODULITH_BOUNDARIES = "01-modulith-package-boundaries.md";

    private static final Set<String> ALL_MANAGED_RULE_FILES = Set.of(
        RULE_QUARKUS_PANACHE,
        RULE_REST_VALIDATION,
        RULE_REACTIVE_MESSAGING,
        RULE_ANGULAR_SIGNALS,
        RULE_CONTRACT_SYNC,
        RULE_MODULITH_BOUNDARIES
    );

    @Option(names = {"-t", "--type"}, description = "Archetype profile (rest-panache, reactive-messaging, fullstack-angular, modulith)", defaultValue = "rest-panache")
    private String type = "rest-panache";

    @Option(names = {"--force"}, description = "Force overwrite existing configuration files")
    private boolean force;

    @Override
    public Integer call() {
        ArchetypeType archetype = ArchetypeType.fromString(type);
        Path targetRoot = getWorkspaceRoot();
        WorkspaceJailValidator jail = new WorkspaceJailValidator(targetRoot);

        Path agentsDir = jail.validateAndResolve(".agents");
        Path rulesDir = jail.validateAndResolve(".agents/rules");
        RepoPath yamlPath = jail.validateForWrite(".agents/dev-agent.yaml");

        try {
            if (!Files.exists(agentsDir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(agentsDir);
            }
            if (!Files.exists(rulesDir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(rulesDir);
            }

            if (Files.exists(yamlPath.toPath(), LinkOption.NOFOLLOW_LINKS) && !force) {
                String existingYaml = PathGuard.readRegularFileBounded(yamlPath.toPath(), PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
                if (!existingYaml.contains("Archetype: " + archetype.getId())) {
                    getErr().printf("[dev-agent] Workspace already initialized with different archetype. Use --force to overwrite.%n");
                    return 1;
                }
            } else {
                String yamlContent = generateYamlConfig(archetype);
                Files.writeString(
                    yamlPath.toPath(),
                    yamlContent,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS
                );
            }

            if (force) {
                cleanObsoleteManagedRules(rulesDir, archetype);
            }

            scaffoldArchetypeRules(rulesDir, archetype, jail);

            getOut().printf("[dev-agent] Initialized workspace configuration for archetype '%s' in .agents/%n", archetype.getId());
            return 0;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to scaffold .agents configuration", e);
        }
    }

    @Override
    public void run() {
        call();
    }

    private String generateYamlConfig(ArchetypeType archetype) {
        return ArchetypeTemplateLoader.loadYamlConfig(archetype);
    }

    private void scaffoldArchetypeRules(Path rulesDir, ArchetypeType archetype, WorkspaceJailValidator jail) throws IOException {
        for (String ruleFile : getManagedRuleFilesForArchetype(archetype)) {
            String content = ArchetypeTemplateLoader.loadRule(archetype, ruleFile);
            writeRuleIfMissing(rulesDir.resolve(ruleFile), content, jail);
        }
    }

    private void writeRuleIfMissing(Path path, String content, WorkspaceJailValidator jail) throws IOException {
        RepoPath repoPath = jail.validateForWrite(path.toString());
        if (!Files.exists(repoPath.toPath(), LinkOption.NOFOLLOW_LINKS) || force) {
            Files.writeString(
                repoPath.toPath(),
                content.stripIndent(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            );
        }
    }

    private void cleanObsoleteManagedRules(Path rulesDir, ArchetypeType newArchetype) throws IOException {
        Set<String> activeRules = getManagedRuleFilesForArchetype(newArchetype);
        for (String ruleFile : ALL_MANAGED_RULE_FILES) {
            if (!activeRules.contains(ruleFile)) {
                Path obsolete = rulesDir.resolve(ruleFile);
                if (Files.exists(obsolete, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(obsolete)) {
                    Files.delete(obsolete);
                }
            }
        }
    }

    private static Set<String> getManagedRuleFilesForArchetype(ArchetypeType archetype) {
        return switch (archetype) {
            case REST_PANACHE -> Set.of(RULE_QUARKUS_PANACHE, RULE_REST_VALIDATION);
            case REACTIVE_MESSAGING -> Set.of(RULE_REACTIVE_MESSAGING);
            case FULLSTACK_ANGULAR -> Set.of(RULE_ANGULAR_SIGNALS, RULE_CONTRACT_SYNC);
            case MODULITH -> Set.of(RULE_MODULITH_BOUNDARIES);
        };
    }
}
