package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.CognitivePlanner;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

@Dependent
@Unremovable
@Command(
    name = "plan",
    description = "Analyzes requirements and generates a phased implementation DAG",
    mixinStandardHelpOptions = true
)
public class PlanCommand extends BaseAgentCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The user story, requirement, or feature specification", arity = "0..1")
    private String story = "";

    @Option(names = {"-y", "--yes"}, description = "Automatically accept generated plan without interactive confirmation")
    private boolean yes;

    @Option(names = {"--offline"}, description = "Run strictly with offline local Ollama models")
    private boolean offline;

    private final @Nullable CognitivePlanner cognitivePlanner;
    private final @Nullable CognitiveContextLoader contextLoader;
    private final DevAgentConfigLoader configLoader;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public PlanCommand(
        CognitivePlanner cognitivePlanner,
        CognitiveContextLoader contextLoader,
        DevAgentConfigLoader configLoader,
        Event<UiEvent> uiEvents
    ) {
        this.cognitivePlanner = cognitivePlanner;
        this.contextLoader = contextLoader;
        this.configLoader = configLoader;
        this.uiEvents = uiEvents;
    }

    public PlanCommand() {
        this.cognitivePlanner = null;
        this.contextLoader = null;
        this.configLoader = new DevAgentConfigLoader();
        this.uiEvents = null;
    }

    @Override
    public void run() {
        call();
    }

    @Override
    public Integer call() {
        PrintWriter out = getOut();
        if (story.isBlank()) {
            out.println("[dev-agent] Please provide a requirement or story description to plan.");
            return 0;
        }
        out.println("[dev-agent] Generating phased plan for: " + story);
        if (offline) {
            String offlineMsg = "Offline mode enabled (--offline); restricting planning to local models/context.";
            out.println("[dev-agent] " + offlineMsg);
            emitInfo(offlineMsg);
        }
        if (isNull(cognitivePlanner) || isNull(contextLoader)) {
            return 0;
        }
        Path repoRoot = getWorkspaceRoot();
        DevAgentConfig config = configLoader.loadForWorkspace(repoRoot);
        if (offline) {
            Optional<String> providerOpt = config.models().planner().provider();
            if (providerOpt.isPresent() && !isLocalProvider(providerOpt.get())) {
                getErr().println(
                    "[dev-agent] Offline mode (--offline) forbids remote planner provider '" + providerOpt.get() + "'."
                );
                return 1;
            }
        }
        CognitiveContext ctx = contextLoader.load(repoRoot, repoRoot, story, config);
        ImplementationPlan plan = cognitivePlanner.draftPlan(TaskId.of("plan"), story, ctx);
        renderPlan(out, plan);
        emitInfo("Plan drafted: " + plan.summary());
        confirmInteractive(out);
        return 0;
    }

    private void emitInfo(String message) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(UiEvent.info(TaskId.of("plan"), CognitivePhase.PLANNING.name(), message));
        }
    }

    private static boolean isLocalProvider(String provider) {
        String normalized = provider.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() || "ollama".equals(normalized) || "local".equals(normalized);
    }

    private void renderPlan(PrintWriter out, ImplementationPlan plan) {
        out.println("[dev-agent] Plan Summary: " + plan.summary());
        for (int i = 0; i < plan.phases().size(); i++) {
            out.printf("  %d. %s%n", i + 1, plan.phases().get(i));
        }
        if (!plan.targetFiles().isEmpty()) {
            out.println("  Target files: " + String.join(", ", plan.targetFiles()));
        }
        if (!plan.verificationSteps().isEmpty()) {
            out.println("  Verification: " + String.join(", ", plan.verificationSteps()));
        }
    }

    private void confirmInteractive(PrintWriter out) {
        if (yes || !isInteractive()) {
            return;
        }
        out.print("Accept generated plan? [y/N]: ");
        out.flush();
        try {
            String reply = getIn().readLine();
            String normalized = Objects.requireNonNullElse(reply, "").trim().toLowerCase(Locale.ROOT);
            if (!"y".equals(normalized) && !"yes".equals(normalized)) {
                out.println("[dev-agent] Plan not accepted.");
            }
        } catch (IOException _) {
            out.println("[dev-agent] Plan not accepted.");
        }
    }

    public String getStory() {
        return story;
    }

    public boolean isYes() {
        return yes;
    }

    public boolean isOffline() {
        return offline;
    }
}
