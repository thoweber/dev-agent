package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.SonarIssue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SonarIssueMotherTest {

    @Test
    @DisplayName("Given SonarIssueMother - when creating unusedPrivateMethod fixture - then populates java:S1144 rule")
    void givenMother_whenCreatingFixture_thenPopulatesRule() {
        SonarIssue issue = SonarIssueMother.unusedPrivateMethod("KEY-9");

        assertThat(issue.key()).isEqualTo("KEY-9");
        assertThat(issue.rule()).isEqualTo("java:S1144");
        assertThat(issue.severity()).isEqualTo("MAJOR");
    }
}
