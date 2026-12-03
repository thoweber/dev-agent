package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.SonarIssueMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SonarIssueTest {

    @Test
    @DisplayName("Given SonarIssue builder - when built and copied - then retains rule details")
    void givenBuilder_whenBuilt_thenRetainsDetails() {
        SonarIssue issue = SonarIssueMother.unusedPrivateMethod("AY-1");
        SonarIssue updated = issue.toBuilder().line(42).build();

        assertThat(issue.key()).isEqualTo("AY-1");
        assertThat(issue.rule()).isEqualTo("java:S1144");
        assertThat(updated.line()).isEqualTo(42);
    }
}
