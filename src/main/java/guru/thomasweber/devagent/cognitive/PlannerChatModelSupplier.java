package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.Optional;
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

    private final Supplier<Optional<ChatModel>> chatModelSupplier;
    private final Supplier<LaunchMode> launchModeSupplier;

    @Inject
    public PlannerChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(FallbackChatModelFactory.toSupplier(chatModelInstance), LaunchMode::current);
    }

    public PlannerChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this(
            FallbackChatModelFactory.toSupplier(chatModelInstance),
            FallbackChatModelFactory.fixedLaunchMode(launchModeOverride)
        );
    }

    public PlannerChatModelSupplier() {
        this(Optional::empty, LaunchMode::current);
    }

    private PlannerChatModelSupplier(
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
