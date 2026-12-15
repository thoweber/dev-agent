package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.FullStackPlannerAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.workspace.UiEventPublisher;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

@Dependent
@Unremovable
@Command(
    name = "plan",
    description = "Analyzes requirements and generates a phased implementation DAG",
    mixinStandardHelpOptions = true
)
public class PlanCommand extends BaseAgentCommand {

    @Parameters(index = "0", description = "The user story, requirement, or feature specification", arity = "0..1")
    private String story;

    @Option(names = {"-y", "--yes"}, description = "Automatically accept generated plan without interactive confirmation")
    private boolean yes;

    @Option(names = {"--offline"}, description = "Run strictly with offline local Ollama models")
    private boolean offline;

    private final FullStackPlannerAiService plannerAiService;
    private final CognitiveContextLoader contextLoader;
    private final DevAgentConfigLoader configLoader;
    private final UiEventPublisher uiEventPublisher;

    @Inject
    public PlanCommand(
        FullStackPlannerAiService plannerAiService,
        CognitiveContextLoader contextLoader,
        DevAgentConfigLoader configLoader,
        UiEventPublisher uiEventPublisher
    ) {
        this.plannerAiService = plannerAiService;
        this.contextLoader = contextLoader;
        this.configLoader = Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new);
        this.uiEventPublisher = Objects.requireNonNullElseGet(uiEventPublisher, UiEventPublisher::new);
    }

    public PlanCommand() {
        this(null, null, new DevAgentConfigLoader(), new UiEventPublisher());
    }

    @Override
    public void run() {
        PrintWriter out = getOut();
        if (isNull(story) || story.isBlank()) {
            out.println("[dev-agent] Please provide a requirement or story description to plan.");
            return;
        }
        out.println("[dev-agent] Generating phased plan for: " + story);
        if (isNull(plannerAiService) || isNull(contextLoader)) {
            return;
        }
        Path repoRoot = getWorkspaceRoot();
        DevAgentConfig config = configLoader.loadForWorkspace(repoRoot);
        CognitiveContextLoader.CognitiveContext ctx = contextLoader.load(repoRoot, repoRoot, story, config);
        ImplementationPlan plan = plannerAiService.draftPlan(
            story,
            ctx.rulesContext(),
            ctx.formattedAdrs(),
            ctx.frameworkGuidance()
        );
        if (nonNull(plan)) {
            renderPlan(out, plan);
            uiEventPublisher.publish(DiagnosticEvent.builder()
                .taskId("plan")
                .phase(CognitivePhase.PLANNING.name())
                .level(DiagnosticLevel.INFO)
                .message("Plan drafted: " + plan.summary())
                .timestamp(Instant.now())
                .build());
            confirmInteractive(out);
        }
    }

    private void renderPlan(PrintWriter out, ImplementationPlan plan) {
        out.println("[dev-agent] Plan Summary: " + Objects.requireNonNullElse(plan.summary(), ""));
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
