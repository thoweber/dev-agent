package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Dynamic ChatModel supplier for {@link FullStackCodeSynthesizerAiService}.
 */
@ApplicationScoped
public class CoderChatModelSupplier implements Supplier<ChatModel> {

    private static final String TEST_RESPONSE = "Code synthesis completed (offline test stub).";
    private static final String NORMAL_RESPONSE =
        "Code synthesis failed: No ChatModel bean registered in production runtime.";

    private final Supplier<Optional<ChatModel>> chatModelSupplier;
    private final Supplier<LaunchMode> launchModeSupplier;

    @Inject
    public CoderChatModelSupplier(Instance<ChatModel> chatModelInstance) {
        this(FallbackChatModelFactory.toSupplier(chatModelInstance), LaunchMode::current);
    }

    public CoderChatModelSupplier(Instance<ChatModel> chatModelInstance, LaunchMode launchModeOverride) {
        this(
            FallbackChatModelFactory.toSupplier(chatModelInstance),
            FallbackChatModelFactory.fixedLaunchMode(launchModeOverride)
        );
    }

    public CoderChatModelSupplier() {
        this(Optional::empty, LaunchMode::current);
    }

    private CoderChatModelSupplier(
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
