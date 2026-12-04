package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.GitHubCoordinate;

/**
 * Object Mother factory providing canonical {@link GitHubCoordinate} fixtures for remote delivery tests.
 */
public final class GitHubCoordinateMother {

    private GitHubCoordinateMother() {}

    public static GitHubCoordinate.GitHubCoordinateBuilder builder() {
        return GitHubCoordinate.builder()
            .host("github.com")
            .owner("thoweber")
            .repo("dev-agent")
            .apiBaseUrl("https://api.github.com")
            .graphqlUrl("https://api.github.com/graphql");
    }

    public static GitHubCoordinate githubCom() {
        return builder().build();
    }

    public static GitHubCoordinate localMockServer(int port) {
        return GitHubCoordinate.builder()
            .host("127.0.0.1")
            .owner("thoweber")
            .repo("dev-agent")
            .apiBaseUrl("http://127.0.0.1:" + port)
            .graphqlUrl("http://127.0.0.1:" + port + "/graphql")
            .build();
    }
}
