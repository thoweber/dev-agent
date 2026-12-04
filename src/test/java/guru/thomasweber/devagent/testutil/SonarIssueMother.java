package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.SonarIssue;

/**
 * Object Mother factory providing canonical fixtures for {@link SonarIssue}.
 */
public final class SonarIssueMother {

    private SonarIssueMother() {}

    public static SonarIssue.SonarIssueBuilder builder(String key, String rule) {
        return SonarIssue.builder()
            .key(key)
            .rule(rule)
            .severity("MAJOR")
            .component("thoweber_dev-agent:src/main/java/guru/thomasweber/devagent/App.java")
            .line(18)
            .message("Fix rule " + rule);
    }

    public static SonarIssue unusedPrivateMethod(String key) {
        return builder(key, "java:S1144")
            .message("Remove this unused private method.")
            .build();
    }
}
