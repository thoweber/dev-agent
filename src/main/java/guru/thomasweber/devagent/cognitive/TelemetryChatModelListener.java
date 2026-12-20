package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * LangChain4j {@link ChatModelListener} that automatically forwards every model response
 * into the active {@link LlmTelemetryRecorder} {@link ScopedValue} scope (ADR-016, ADR-017).
 */
@ApplicationScoped
@RegisterForReflection
public class TelemetryChatModelListener implements ChatModelListener {

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        LlmTelemetryRecorder.capture(responseContext.chatResponse());
    }
}
