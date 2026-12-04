package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RemediationChatModelSupplierTest {

    @Test
    @DisplayName("Given resolvable ChatModel CDI bean - when get() called - then returns active bean")
    void givenResolvableBean_whenGet_thenReturnsBean() {
        ChatModel custom = mock(ChatModel.class);
        @SuppressWarnings("unchecked")
        Instance<ChatModel> instance = mock(Instance.class);
        when(instance.isResolvable()).thenReturn(true);
        when(instance.get()).thenReturn(custom);

        RemediationChatModelSupplier supplier = new RemediationChatModelSupplier(instance);
        assertThat(supplier.get()).isSameAs(custom);
    }

    @Test
    @DisplayName("Given unresolvable ChatModel CDI bean - when get() called in TEST and NORMAL modes - then returns deterministic fallback models")
    void givenNoRegisteredBean_whenGetCalled_thenHandlesLaunchModes() {
        @SuppressWarnings("unchecked")
        Instance<ChatModel> unresolvable = mock(Instance.class);
        when(unresolvable.isResolvable()).thenReturn(false);

        ChatRequest req = ChatRequest.builder().messages(UserMessage.from("fix build")).build();
        ChatModel testFallback = new RemediationChatModelSupplier(unresolvable, LaunchMode.TEST).get();
        ChatModel prodFallback = new RemediationChatModelSupplier(null, LaunchMode.NORMAL).get();

        assertThat(testFallback.doChat(req).aiMessage().text()).contains("offline test stub");
        assertThat(prodFallback.doChat(req).aiMessage().text()).contains("No ChatModel bean registered");
    }
}
