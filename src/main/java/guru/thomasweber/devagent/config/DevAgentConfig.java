package guru.thomasweber.devagent.config;

import io.quarkus.runtime.annotations.RegisterForReflection;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Strongly-typed declarative configuration model mapping {@code .agents/dev-agent.yaml}.
 */
@RegisterForReflection
@ConfigMapping(prefix = "agent")
public interface DevAgentConfig {

    Optional<String> archetype();

    WorkspaceConfig workspace();

    BuildConfig build();

    ContractConfig contract();

    ModelsConfig models();

    KnowledgeConfig knowledge();

    IsolationConfig isolation();

    DeliveryConfig delivery();

    BudgetConfig budget();

    @WithDefault("2")
    @WithName("max-concurrent-workers")
    int maxConcurrentWorkers();

    NotificationsConfig notifications();

    LoggingConfig logging();

    @WithName("pre-commit")
    PreCommitConfig preCommit();

    LearningConfig learning();

    interface WorkspaceConfig {
        @WithDefault(".")
        @WithName("backend-root")
        String backendRoot();

        @WithDefault("frontend")
        @WithName("frontend-root")
        String frontendRoot();

        @WithName("active-backend-module")
        Optional<String> activeBackendModule();
    }

    interface BuildConfig {
        BackendBuildConfig backend();

        FrontendBuildConfig frontend();

        interface BackendBuildConfig {
            @WithName("executable")
            Optional<String> executable();

            @WithName("extra-args")
            Optional<List<String>> extraArgs();

            @WithName("dev-services")
            DevServicesConfig devServices();

            @WithDefault("target-agent")
            @WithName("target-dir")
            String targetDir();

            @WithName("error-prone")
            ErrorProneConfig errorProne();

            interface DevServicesConfig {
                @WithDefault("false")
                @WithName("enabled")
                boolean enabled();
            }

            interface ErrorProneConfig {
                @WithDefault("true")
                @WithName("enabled")
                boolean enabled();

                @WithDefault("2.51.0")
                @WithName("version")
                String version();
            }
        }

        interface FrontendBuildConfig {
            @WithName("executable")
            Optional<String> executable();

            @WithName("custom-test-command")
            Optional<String> customTestCommand();

            @WithName("custom-type-check-command")
            Optional<String> customTypeCheckCommand();
        }
    }

    interface ContractConfig {
        @WithDefault("false")
        @WithName("enabled")
        boolean enabled();

        SpecConfig spec();

        ClientConfig client();

        interface SpecConfig {
            @WithName("strategy")
            Optional<String> strategy();

            @WithName("output-file")
            Optional<String> outputFile();
        }

        interface ClientConfig {
            @WithName("tool")
            Optional<String> tool();

            @WithName("target-dir")
            Optional<String> targetDir();

            @WithName("generator")
            Optional<String> generator();

            @WithName("additional-properties")
            Map<String, String> additionalProperties();
        }
    }

    interface ModelsConfig {
        PlannerConfig planner();

        GatekeeperConfig gatekeeper();

        CoderConfig coder();

        FallbackConfig fallback();

        interface ModelEndpointConfig {
            @WithName("provider")
            Optional<String> provider();

            @WithName("model-name")
            Optional<String> modelName();

            @WithName("temperature")
            Optional<Double> temperature();
        }

        interface PlannerConfig extends ModelEndpointConfig {}

        interface GatekeeperConfig extends ModelEndpointConfig {}

        interface CoderConfig extends ModelEndpointConfig {}

        interface FallbackConfig extends ModelEndpointConfig {
            @WithName("endpoint")
            Optional<String> endpoint();
        }
    }

    interface KnowledgeConfig {
        @WithName("rules-paths")
        Optional<List<String>> rulesPaths();

        RetrievalConfig retrieval();

        interface RetrievalConfig {
            @WithDefault("bm25")
            @WithName("engine")
            String engine();

            @WithDefault("4")
            @WithName("max-adrs-per-prompt")
            int maxAdrsPerPrompt();

            @WithDefault("0.65")
            @WithName("min-relevance-score")
            double minRelevanceScore();
        }
    }

    interface IsolationConfig {
        @WithDefault("true")
        @WithName("use-worktrees")
        boolean useWorktrees();

        @WithDefault("feature/{task-id}-{story-slug}")
        @WithName("branch-template")
        String branchTemplate();

        @WithDefault("true")
        @WithName("auto-stash-uncommitted")
        boolean autoStashUncommitted();

        @WithDefault("true")
        @WithName("auto-prune-on-complete")
        boolean autoPruneOnComplete();
    }

    interface DeliveryConfig {
        GithubConfig github();

        CiConfig ci();

        SonarConfig sonar();

        CoderabbitConfig coderabbit();

        interface GithubConfig {
            @WithDefault("main")
            @WithName("target-branch")
            String targetBranch();

            @WithDefault("true")
            @WithName("draft")
            boolean draft();

            @WithName("labels")
            Optional<List<String>> labels();

            @WithDefault("https://api.github.com")
            @WithName("api-base-url")
            String apiBaseUrl();
        }

        interface CiConfig {
            @WithDefault("true")
            @WithName("enabled")
            boolean enabled();

            @WithDefault("20m")
            @WithName("timeout")
            String timeout();

            @WithDefault("20s")
            @WithName("poll-interval")
            String pollInterval();

            @WithName("job-filter-regex")
            Optional<String> jobFilterRegex();
        }

        interface SonarConfig {
            @WithDefault("false")
            @WithName("enabled")
            boolean enabled();

            @WithName("project-key")
            Optional<String> projectKey();

            @WithDefault("https://sonarcloud.io")
            @WithName("host-url")
            String hostUrl();
        }

        interface CoderabbitConfig {
            @WithDefault("true")
            @WithName("enabled")
            boolean enabled();

            @WithDefault("2")
            @WithName("max-bot-turns")
            int maxBotTurns();

            @WithDefault("10m")
            @WithName("poll-timeout")
            String pollTimeout();

            @WithDefault("20s")
            @WithName("poll-interval")
            String pollInterval();
        }
    }

    interface BudgetConfig {
        @WithDefault("2.00")
        @WithName("max-task-cost-usd")
        double maxTaskCostUsd();

        @WithDefault("250000")
        @WithName("max-task-tokens")
        long maxTaskTokens();

        @WithDefault("3")
        @WithName("max-self-healing-retries")
        int maxSelfHealingRetries();

        @WithDefault("rollback")
        @WithName("on-limit-exceeded")
        String onLimitExceeded();
    }

    interface NotificationsConfig {
        @WithDefault("true")
        @WithName("desktop-enabled")
        boolean desktopEnabled();

        @WithDefault("true")
        @WithName("on-success")
        boolean onSuccess();

        @WithDefault("true")
        @WithName("on-failure")
        boolean onFailure();
    }

    interface LoggingConfig {
        @WithDefault("false")
        @WithName("enabled")
        boolean enabled();

        @WithDefault("WARN")
        @WithName("level")
        String level();

        @WithDefault("true")
        @WithName("file-enabled")
        boolean fileEnabled();

        @WithDefault("false")
        @WithName("console-enabled")
        boolean consoleEnabled();

        @WithName("dir")
        Optional<String> dir();

        @WithDefault("50")
        @WithName("max-files")
        int maxFiles();
    }

    interface PreCommitConfig {
        @WithName("secret-scan")
        SecretScanConfig secretScan();

        OsvConfig osv();

        interface SecretScanConfig {
            @WithDefault("true")
            @WithName("enabled")
            boolean enabled();
        }

        interface OsvConfig {
            @WithDefault("true")
            @WithName("enabled")
            boolean enabled();

            @WithDefault("https://api.osv.dev")
            @WithName("api-base-url")
            String apiBaseUrl();

            @WithDefault("false")
            @WithName("fail-on-network-error")
            boolean failOnNetworkError();
        }
    }

    interface LearningConfig {
        @WithDefault("true")
        @WithName("enabled")
        boolean enabled();

        @WithDefault(".agents/lessons")
        @WithName("lessons-dir")
        String lessonsDir();

        @WithDefault(".agents/rules/learned")
        @WithName("learned-rules-dir")
        String learnedRulesDir();

        @WithDefault("true")
        @WithName("clean-run-fast-skip")
        boolean cleanRunFastSkip();
    }
}
