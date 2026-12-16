package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GraphQlErrorValidatorTest {

    @Test
    @DisplayName("Given GraphQL response payloads - when validating errors - then passes clean payloads and redacts error tokens")
    void givenGraphQlResponses_whenValidated_thenHandlesCleanAndErrorPayloads() {
        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        ObjectNode okNode = mapper.createObjectNode();
        okNode.putObject("data");

        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        GraphQlErrorValidator.validateNoGraphQlErrors(okNode, "ok", secretFilter);
        GraphQlErrorValidator.validateNoGraphQlErrors(null, "null", secretFilter);

        ObjectNode errNode = mapper.createObjectNode();
        errNode.putArray("errors").addObject().put("message", "token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234");
        assertThatThrownBy(() -> GraphQlErrorValidator.validateNoGraphQlErrors(errNode, "query", secretFilter))
            .isInstanceOf(RemoteException.class)
            .hasMessageNotContaining("ghp_1234567890");
    }
}
