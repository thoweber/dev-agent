package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.SonarIssueMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SonarQualityGateResultTest {

    @Test
    @DisplayName("Given mutable or null issue list - when constructed - then defensively copies issues")
    void givenMutableOrNullIssues_whenConstructed_thenDefensivelyCopies() {
        SonarIssue issue = SonarIssueMother.unusedPrivateMethod("AY-2");
        List<SonarIssue> mutable = new ArrayList<>(List.of(issue));

        SonarQualityGateResult result = new SonarQualityGateResult("ERROR", mutable);
        mutable.clear();

        assertThat(result.status()).isEqualTo("ERROR");
        assertThat(result.issues()).containsExactly(issue);
        assertThat(new SonarQualityGateResult("OK", null).issues()).isEmpty();
    }
}
