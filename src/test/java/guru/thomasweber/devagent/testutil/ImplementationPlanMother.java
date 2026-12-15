package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.ImplementationPlan;

import java.util.List;

/**
 * Canonical test data mother for {@link ImplementationPlan} records.
 */
public final class ImplementationPlanMother {

    private ImplementationPlanMother() {
    }

    public static ImplementationPlan.ImplementationPlanBuilder builder() {
        return ImplementationPlan.builder()
            .summary("Implement health check endpoint")
            .phases(List.of("1. Write failing QuarkusTest", "2. Implement JAX-RS resource"))
            .targetFiles(List.of("src/main/java/HealthResource.java", "src/test/java/HealthResourceTest.java"))
            .verificationSteps(List.of("./mvnw test -Dtest=HealthResourceTest"));
    }

    public static ImplementationPlan simple() {
        return builder().build();
    }
}
