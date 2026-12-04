package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.function.Supplier;

/**
 * Dynamic ChatModel supplier for {@link RemoteRemediationAiService}.
 * Resolves active ChatModel CDI bean when configured, or provides deterministic fallback
 * behavior in test and unconfigured runtime environments.
 */
@ApplicationScoped
public class RemediationChatModelSupplier implements Supplier<ChatModel> {

    private static final String TEST_RESPONSE = "Remediation completed (offline test stub).";
    private static final String NORMAL_RESPONSE =
        "Remediation failed: No ChatModel bean registered in production runtime.";

    private final Instance<ChatModel> chatModelInstance;
    private final LaunchMode launchModeOverride;

    @Inject
    public RemediationChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(chatModelInstance, null);
    }

    public RemediationChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this.chatModelInstance = chatModelInstance;
        this.launchModeOverride = launchModeOverride;
    }

    public RemediationChatModelSupplier() {
        this(null, null);
    }

    @Override
    public ChatModel get() {
        return FallbackChatModelFactory.resolveOrFallback(chatModelInstance, launchModeOverride, TEST_RESPONSE, NORMAL_RESPONSE);
    }
}
