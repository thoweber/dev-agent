package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Dynamic ChatModel supplier for UniversalArchitectGatekeeperAiService.
 * Resolves active ChatModel CDI bean when configured, or provides an offline
 * fallback stub when running without an external LLM provider.
 */
@ApplicationScoped
public class GatekeeperChatModelSupplier implements Supplier<ChatModel> {

    private static final String TEST_RESPONSE =
        "{\"approved\":true,\"summary\":\"Invariants verified (offline test stub)\",\"violations\":[],\"recommendations\":[]}";
    private static final String TEST_POSTMORTEM_RESPONSE =
        "{\"generalizable\":false,\"rootCauseCategory\":\"NONE\",\"ruleOutcome\":\"NO_RULE\",\"targetRuleSlug\":\"\","
            + "\"lessonTitle\":\"Offline test post-mortem\",\"lessonMarkdown\":\"No regressions in offline test stub.\","
            + "\"ruleTitle\":\"\",\"ruleSummary\":\"\",\"ruleBody\":\"\"}";
    private static final String NORMAL_RESPONSE =
        "{\"approved\":false,\"summary\":\"Architectural evaluation failed: No ChatModel bean registered in production runtime.\",\"violations\":[\"No ChatModel bean registered\"],\"recommendations\":[\"Configure an LLM provider such as Ollama, OpenAI, or Anthropic\"]}";
    private static final String NORMAL_POSTMORTEM_RESPONSE =
        "{\"generalizable\":false,\"rootCauseCategory\":\"UNCONFIGURED\",\"ruleOutcome\":\"NO_RULE\",\"targetRuleSlug\":\"\","
            + "\"lessonTitle\":\"Post-mortem skipped\",\"lessonMarkdown\":\"No ChatModel bean registered in production runtime.\","
            + "\"ruleTitle\":\"\",\"ruleSummary\":\"\",\"ruleBody\":\"\"}";

    private final Instance<ChatModel> chatModelInstance;
    private final LaunchMode launchModeOverride;

    @Inject
    public GatekeeperChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(chatModelInstance, null);
    }

    public GatekeeperChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this.chatModelInstance = chatModelInstance;
        this.launchModeOverride = launchModeOverride;
    }

    public GatekeeperChatModelSupplier() {
        this(null, null);
    }

    @Override
    public ChatModel get() {
        return FallbackChatModelFactory.resolveOrDispatch(
            chatModelInstance,
            launchModeOverride,
            req -> isPostMortemPrompt(req) ? TEST_POSTMORTEM_RESPONSE : TEST_RESPONSE,
            req -> isPostMortemPrompt(req) ? NORMAL_POSTMORTEM_RESPONSE : NORMAL_RESPONSE
        );
    }

    private static boolean isPostMortemPrompt(ChatRequest request) {
        return Objects.toString(request, "").contains("<remediation_diff>");
    }
}
