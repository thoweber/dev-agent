package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import guru.thomasweber.devagent.model.SessionId;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * 3-Tier Hierarchical Memory store implementing LangChain4j {@link ChatMemory}.
 *
 * <ul>
 *   <li><b>Tier 1 (Pinned Invariants):</b> Preserved system rules and conventions.</li>
 *   <li><b>Tier 2 (Pinned Task Spec):</b> Preserved user story and approved plan.</li>
 *   <li><b>Tier 3 (Sliding Scratchpad):</b> Bounded conversational turns, atomically evicting tool calls with results.</li>
 * </ul>
 */
public class HierarchicalMemoryStore implements ChatMemory {

    private static final int MAX_SCRATCHPAD_TURNS = 4;
    private static final int MAX_SCRATCHPAD_MESSAGES = 24;

    private final SessionId sessionId;
    private final Object lock = new Object();
    private final List<SystemMessage> pinnedInvariants = new ArrayList<>();
    private @Nullable UserMessage pinnedTaskSpec;
    private final Deque<ChatMessage> slidingScratchpad = new ArrayDeque<>();

    public HierarchicalMemoryStore(SessionId sessionId) {
        this.sessionId = sessionId;
    }

    @Override
    public Object id() {
        return sessionId.value();
    }

    public SessionId sessionId() {
        return sessionId;
    }

    public void pinInvariants(String invariants) {
        if (!invariants.isBlank()) {
            synchronized (lock) {
                this.pinnedInvariants.clear();
                this.pinnedInvariants.add(new SystemMessage(invariants));
            }
        }
    }

    public void pinTaskSpecification(String story, String planJson) {
        String effectiveStory = story;
        if (story.isBlank()) {
            effectiveStory = "No story specified";
        }
        String effectivePlan = planJson;
        if (planJson.isBlank()) {
            effectivePlan = "{}";
        }
        String content = String.format("### TASK SPECIFICATION%n%s%n%n### APPROVED IMPLEMENTATION PLAN%n%s",
            effectiveStory,
            effectivePlan);
        synchronized (lock) {
            this.pinnedTaskSpec = new UserMessage(content);
        }
    }

    @Override
    public void add(ChatMessage message) {
        synchronized (lock) {
            if (message instanceof SystemMessage systemMessage) {
                boolean alreadyPresent = pinnedInvariants.stream()
                    .anyMatch(sm -> Objects.equals(sm.text(), systemMessage.text()));
                if (!alreadyPresent) {
                    this.pinnedInvariants.add(systemMessage);
                }
                return;
            }

            // Drop orphaned tool execution results whose request is not present
            if (message instanceof ToolExecutionResultMessage toolResult && !hasMatchingRequest(toolResult)) {
                return;
            }

            slidingScratchpad.addLast(message);
            trimScratchpad();
        }
    }

    private boolean hasMatchingRequest(ToolExecutionResultMessage result) {
        if (isNull(result.id()) || result.id().isBlank()) {
            return false;
        }
        for (ChatMessage msg : slidingScratchpad) {
            if (msg instanceof AiMessage ai && ai.hasToolExecutionRequests() && hasMatchingId(ai, result.id())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasMatchingId(AiMessage ai, String resultId) {
        for (ToolExecutionRequest req : ai.toolExecutionRequests()) {
            if (nonNull(req.id()) && req.id().equals(resultId)) {
                return true;
            }
        }
        return false;
    }

    private void trimScratchpad() {
        while (countTurns() > MAX_SCRATCHPAD_TURNS) {
            evictOldestTurn();
        }
        while (countTurns() > 1 && slidingScratchpad.size() > MAX_SCRATCHPAD_MESSAGES) {
            evictOldestTurn();
        }
    }

    private int countTurns() {
        int count = 0;
        ChatMessage first = slidingScratchpad.peekFirst();
        if (first instanceof AiMessage) {
            count++;
        }
        for (ChatMessage msg : slidingScratchpad) {
            if (msg instanceof UserMessage) {
                count++;
            }
        }
        return count;
    }

    private void evictOldestTurn() {
        slidingScratchpad.pollFirst();
        evictUntilNextUserMessage();
    }

    private void evictUntilNextUserMessage() {
        while (!slidingScratchpad.isEmpty() && !(slidingScratchpad.peekFirst() instanceof UserMessage)) {
            ChatMessage next = slidingScratchpad.pollFirst();
            if (next instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                purgeLeadingToolResults();
            }
        }
    }

    private void purgeLeadingToolResults() {
        while (slidingScratchpad.peekFirst() instanceof ToolExecutionResultMessage) {
            slidingScratchpad.pollFirst();
        }
    }

    @Override
    public List<ChatMessage> messages() {
        synchronized (lock) {
            List<ChatMessage> assembled = new ArrayList<>(pinnedInvariants);
            if (nonNull(pinnedTaskSpec)) {
                assembled.add(pinnedTaskSpec);
            }
            assembled.addAll(slidingScratchpad);
            return List.copyOf(assembled);
        }
    }

    @Override
    public void clear() {
        synchronized (lock) {
            pinnedInvariants.clear();
            pinnedTaskSpec = null;
            slidingScratchpad.clear();
        }
    }

    public void clearScratchpad() {
        synchronized (lock) {
            slidingScratchpad.clear();
        }
    }
}
