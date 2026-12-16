package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Dynamic ChatModel supplier for {@link CodeRabbitTriageAiService}.
 */
@ApplicationScoped
public class TriageChatModelSupplier implements Supplier<ChatModel> {

    private static final String TEST_RESPONSE =
        "{\"action\":\"DISMISS\",\"summary\":\"Offline test stub\",\"replyBody\":\"Acknowledged in test mode.\",\"citedAdrId\":null,\"targetFilePath\":null}";
    private static final String NORMAL_RESPONSE =
        "{\"action\":\"DEFER_TO_HUMAN\",\"summary\":\"No ChatModel bean registered\",\"replyBody\":\"Deferring review thread to maintainer.\",\"citedAdrId\":null,\"targetFilePath\":null}";

    private final Supplier<Optional<ChatModel>> chatModelSupplier;
    private final Supplier<LaunchMode> launchModeSupplier;

    @Inject
    public TriageChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(FallbackChatModelFactory.toSupplier(chatModelInstance), LaunchMode::current);
    }

    public TriageChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this(
            FallbackChatModelFactory.toSupplier(chatModelInstance),
            FallbackChatModelFactory.fixedLaunchMode(launchModeOverride)
        );
    }

    public TriageChatModelSupplier() {
        this(Optional::empty, LaunchMode::current);
    }

    private TriageChatModelSupplier(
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
