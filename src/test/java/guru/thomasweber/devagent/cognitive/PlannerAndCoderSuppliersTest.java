package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
    }

    @Test
    @DisplayName("Given resolvable CDI ChatModel bean - when FallbackChatModelFactory and suppliers resolve - then delegates to CDI bean")
    @SuppressWarnings("unchecked")
    void givenResolvableCdiBean_whenSuppliersResolve_thenDelegatesToBean() {
        ChatModel cdiBean = mock(ChatModel.class);
        when(cdiBean.chat(any(ChatRequest.class))).thenReturn(
            ChatResponse.builder().aiMessage(AiMessage.from("cdi-response")).build()
        );
        Instance<ChatModel> resolvable = mock(Instance.class);
        when(resolvable.isResolvable()).thenReturn(true);
        when(resolvable.get()).thenReturn(cdiBean);

        ChatModel resolved = FallbackChatModelFactory.resolveOrFallback(
            FallbackChatModelFactory.toSupplier(resolvable), LaunchMode.NORMAL, "t", "n"
        );
        ChatResponse response = resolved.chat(ChatRequest.builder().messages(UserMessage.from("hi")).build());

        assertThat(response.aiMessage().text()).isEqualTo("cdi-response");
        verify(cdiBean).chat(any(ChatRequest.class));
    }

    @Test
    @DisplayName("Given GatekeeperChatModelSupplier with CDI bean - when post-mortem prompt sent - then enforces temperature 0.0")
    @SuppressWarnings("unchecked")
    void givenGatekeeperSupplierWithCdiBean_whenPostMortemPrompt_thenEnforcesZeroTemperature() {
        ChatModel cdiBean = mock(ChatModel.class);
        when(cdiBean.chat(any(ChatRequest.class))).thenReturn(
            ChatResponse.builder().aiMessage(AiMessage.from("{}")).build()
        );
        Instance<ChatModel> resolvable = mock(Instance.class);
        when(resolvable.isResolvable()).thenReturn(true);
        when(resolvable.get()).thenReturn(cdiBean);

        ChatModel gatekeeperModel = new GatekeeperChatModelSupplier(resolvable, LaunchMode.NORMAL).get();
        gatekeeperModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<remediation_diff>diff</remediation_diff>"))
            .temperature(0.8)
            .build());
        gatekeeperModel.chat(ChatRequest.builder()
            .messages(UserMessage.from("<target_content>class A {}</target_content>"))
            .temperature(0.3)
            .build());

        ArgumentCaptor<ChatRequest> reqCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(cdiBean, times(2)).chat(reqCaptor.capture());
        assertThat(reqCaptor.getAllValues().get(0).temperature()).isEqualTo(0.0);
        assertThat(reqCaptor.getAllValues().get(1).temperature()).isEqualTo(0.3);
    }

    @Test
    @DisplayName("Given default and CDI-injected constructors - when suppliers instantiated - then return non-null fallback models")
    @SuppressWarnings("unchecked")
    void givenConstructors_whenSuppliersInstantiated_thenReturnFallbackModels() {
        Instance<ChatModel> unresolved = mock(Instance.class);
        when(unresolved.isResolvable()).thenReturn(false);

        assertThat(new PlannerChatModelSupplier().get().chat(ChatRequest.builder().messages(UserMessage.from("p")).build())
            .aiMessage().text()).contains("No ChatModel bean registered");
        assertThat(new PlannerChatModelSupplier(unresolved).get().chat(ChatRequest.builder().messages(UserMessage.from("p")).build())
            .aiMessage().text()).contains("No ChatModel bean registered");
        assertThat(new CoderChatModelSupplier().get().chat(ChatRequest.builder().messages(UserMessage.from("c")).build())
            .aiMessage().text()).contains("No ChatModel bean registered");
        assertThat(new CoderChatModelSupplier(unresolved).get().chat(ChatRequest.builder().messages(UserMessage.from("c")).build())
            .aiMessage().text()).contains("No ChatModel bean registered");
    }
}
