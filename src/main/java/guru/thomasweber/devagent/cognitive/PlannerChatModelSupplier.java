package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.function.Supplier;

/**
 * Dynamic ChatModel supplier for {@link FullStackPlannerAiService}.
 */
@ApplicationScoped
public class PlannerChatModelSupplier implements Supplier<ChatModel> {

    private static final String TEST_RESPONSE =
        "{\"summary\":\"Offline test implementation plan\",\"phases\":[\"1. Write failing test\",\"2. Implement minimal code\"],"
            + "\"targetFiles\":[],\"verificationSteps\":[\"./mvnw test\"]}";
    private static final String NORMAL_RESPONSE =
        "{\"summary\":\"Planning failed: No ChatModel bean registered in production runtime.\",\"phases\":[],\"targetFiles\":[],\"verificationSteps\":[]}";

    private final Instance<ChatModel> chatModelInstance;
    private final LaunchMode launchModeOverride;

    @Inject
    public PlannerChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(chatModelInstance, null);
    }

    public PlannerChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this.chatModelInstance = chatModelInstance;
        this.launchModeOverride = launchModeOverride;
    }

    public PlannerChatModelSupplier() {
        this(null, null);
    }

    @Override
    public ChatModel get() {
        return FallbackChatModelFactory.resolveOrFallback(chatModelInstance, launchModeOverride, TEST_RESPONSE, NORMAL_RESPONSE);
    }
}
