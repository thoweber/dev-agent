package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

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

    private final Instance<ChatModel> chatModelInstance;
    private final LaunchMode launchModeOverride;

    @Inject
    public TriageChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(chatModelInstance, null);
    }

    public TriageChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this.chatModelInstance = chatModelInstance;
        this.launchModeOverride = launchModeOverride;
    }

    public TriageChatModelSupplier() {
        this(null, null);
    }

    @Override
    public ChatModel get() {
        return FallbackChatModelFactory.resolveOrFallback(chatModelInstance, launchModeOverride, TEST_RESPONSE, NORMAL_RESPONSE);
    }
}
