package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.Optional;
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

    private final Supplier<Optional<ChatModel>> chatModelSupplier;
    private final Supplier<LaunchMode> launchModeSupplier;

    @Inject
    public RemediationChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(FallbackChatModelFactory.toSupplier(chatModelInstance), LaunchMode::current);
    }

    public RemediationChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this(
            FallbackChatModelFactory.toSupplier(chatModelInstance),
            FallbackChatModelFactory.fixedLaunchMode(launchModeOverride)
        );
    }

    public RemediationChatModelSupplier() {
        this(Optional::empty, LaunchMode::current);
    }

    private RemediationChatModelSupplier(
        Supplier<Optional<ChatModel>> chatModelSupplier,
        Supplier<LaunchMode> launchModeSupplier
    ) {
        this.chatModelSupplier = chatModelSupplier;
        this.launchModeSupplier = launchModeSupplier;
    }

    @Override
    public ChatModel get() {
        return FallbackChatModelFactory.resolveOrFallback(
            chatModelSupplier,
            launchModeSupplier.get(),
            TEST_RESPONSE,
            NORMAL_RESPONSE
        );
    }
}
