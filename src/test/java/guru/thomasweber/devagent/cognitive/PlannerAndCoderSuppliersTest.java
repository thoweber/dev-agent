package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlannerAndCoderSuppliersTest {

    @Test
    @DisplayName("Given PlannerChatModelSupplier without CDI bean - when TEST vs NORMAL - then returns valid plan JSON or diagnostic fallback")
    @SuppressWarnings("unchecked")
    void givenPlannerSupplier_whenResolved_thenReturnsExpectedFallback() {
        Instance<ChatModel> unresolved = mock(Instance.class);
        when(unresolved.isResolvable()).thenReturn(false);

        ChatModel testModel = new PlannerChatModelSupplier(unresolved, LaunchMode.TEST).get();
        ChatResponse testResponse = testModel.chat(ChatRequest.builder().messages(UserMessage.from("plan")).build());
        assertThat(testResponse.aiMessage().text()).contains("\"summary\"").contains("\"phases\"");

        ChatModel normalModel = new PlannerChatModelSupplier(unresolved, LaunchMode.NORMAL).get();
        ChatResponse normalResponse = normalModel.chat(ChatRequest.builder().messages(UserMessage.from("plan")).build());
        assertThat(normalResponse.aiMessage().text()).contains("No ChatModel bean registered");
        assertThat(new PlannerChatModelSupplier()).isNotNull();
    }

    @Test
    @DisplayName("Given CoderChatModelSupplier without CDI bean - when TEST vs NORMAL - then returns deterministic stub or error")
    @SuppressWarnings("unchecked")
    void givenCoderSupplier_whenResolved_thenReturnsExpectedFallback() {
        Instance<ChatModel> unresolved = mock(Instance.class);
        when(unresolved.isResolvable()).thenReturn(false);

        ChatModel testModel = new CoderChatModelSupplier(unresolved, LaunchMode.TEST).get();
        ChatResponse testResponse = testModel.chat(ChatRequest.builder().messages(UserMessage.from("code")).build());
        assertThat(testResponse.aiMessage().text()).contains("offline test stub");

        ChatModel normalModel = new CoderChatModelSupplier(unresolved, LaunchMode.NORMAL).get();
        ChatResponse normalResponse = normalModel.chat(ChatRequest.builder().messages(UserMessage.from("code")).build());
        assertThat(normalResponse.aiMessage().text()).contains("No ChatModel bean registered");
        assertThat(new CoderChatModelSupplier()).isNotNull();
    }

    @Test
    @DisplayName("Given GatekeeperChatModelSupplier without CDI bean - when conductPostMortem prompt vs evaluate prompt - then returns matching schema JSON")
    @SuppressWarnings("unchecked")
    void givenGatekeeperSupplier_whenPostMortemVsEvaluatePrompt_thenReturnsMatchingJson() {
        Instance<ChatModel> unresolved = mock(Instance.class);
        when(unresolved.isResolvable()).thenReturn(false);

        ChatModel testModel = new GatekeeperChatModelSupplier(unresolved, LaunchMode.TEST).get();

        ChatResponse evaluateResponse = testModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<target_content>class A {}</target_content>"))
            .build());
        assertThat(evaluateResponse.aiMessage().text()).contains("\"approved\":true");

        ChatResponse postMortemResponse = testModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<remediation_diff>diff</remediation_diff>"))
            .build());
        assertThat(postMortemResponse.aiMessage().text())
            .contains("\"ruleOutcome\"")
            .contains("\"rootCauseCategory\"");

        ChatModel normalModel = new GatekeeperChatModelSupplier(unresolved, LaunchMode.NORMAL).get();
        assertThat(normalModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<target_content>class A {}</target_content>"))
            .build()).aiMessage().text()).contains("\"approved\":false");
        assertThat(normalModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<remediation_diff>diff</remediation_diff>"))
            .build()).aiMessage().text()).contains("Post-mortem skipped");
        assertThat(new GatekeeperChatModelSupplier()).isNotNull();
    }
}
