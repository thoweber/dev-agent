package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SonarCloudDtosTest {

    @Test
    @DisplayName("Given SonarCloud DTO builders - when built - then expose quality gate and paginated issue payloads")
    void givenSonarDtos_whenBuilt_thenExposeFields() {
        SonarCloudDtos.SonarIssueItem item = SonarCloudDtos.SonarIssueItem.builder()
            .key("AY-10")
            .rule("java:S1144")
            .severity("MAJOR")
            .component("thoweber_dev-agent:src/Main.java")
            .line(14)
            .message("Remove unused method")
            .build();

        SonarCloudDtos.SonarIssuesSearchResponse searchResp = SonarCloudDtos.SonarIssuesSearchResponse.builder()
            .total(1)
            .p(1)
            .ps(100)
            .issues(List.of(item))
            .build();

        SonarCloudDtos.SonarQualityGateResponse gateResp = new SonarCloudDtos.SonarQualityGateResponse(
            new SonarCloudDtos.ProjectStatusDto("OK")
        );

        assertThat(gateResp.projectStatus().status()).isEqualTo("OK");
        assertThat(searchResp.issues()).containsExactly(item);
        assertThat(searchResp.toBuilder().p(2).build().p()).isEqualTo(2);
        assertThat(item.toBuilder().line(20).build().line()).isEqualTo(20);
        assertThat(SonarCloudDtos.SonarIssuesSearchResponse.builder().build().issues()).isEmpty();
    }
}
