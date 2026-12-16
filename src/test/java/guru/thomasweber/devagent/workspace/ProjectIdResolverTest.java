package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import guru.thomasweber.devagent.model.ProjectId;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectIdResolverTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given local directory without git remote - when resolveProjectId called - then returns deterministic UUIDv3 ProjectId")
    void testResolveProjectIdFallback() throws IOException {
        ProjectIdResolver resolver = new ProjectIdResolver();
        ProjectId projectId = resolver.resolveForPath(tempDir);

        assertThat(projectId).isNotNull();
        assertThat(projectId.value().version()).isEqualTo(3);
        assertThat(projectId).isEqualTo(ProjectId.fromCoordinate("local:" + tempDir.toRealPath()));
    }

    @Test
    @DisplayName("Given git remote url across protocols - when normalized - then scrubs credentials, ports and extracts host and repo identifier")
    void testNormalizeRemoteUrlProtocols() {
        ProjectIdResolver resolver = new ProjectIdResolver();

        // SCP syntax
        assertThat(resolver.normalizeRemote("git@github.com:thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // HTTPS standard
        assertThat(resolver.normalizeRemote("https://github.com/thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // HTTPS with plain token
        assertThat(resolver.normalizeRemote("https://oauth2:ghp_secretToken123@github.com/thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // HTTPS with user and password on subgroup
        assertThat(resolver.normalizeRemote("https://user:pass123@gitlab.com/group/subgroup/project.git"))
            .isEqualTo("gitlab.com/group/subgroup/project");

        // SSH with protocol and port
        assertThat(resolver.normalizeRemote("ssh://git@github.com:22/thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // SSH with protocol without port
        assertThat(resolver.normalizeRemote("ssh://git@gitlab.internal.corp/team/project.git"))
            .isEqualTo("gitlab.internal.corp/team/project");

        // SSH with underscore in host (URI.getHost() returns null)
        assertThat(resolver.normalizeRemote("ssh://git@git_host.example/team/repo.git"))
            .isEqualTo("git_host.example/team/repo");

        // Git protocol
        assertThat(resolver.normalizeRemote("git://github.com/thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // Host case insensitivity
        assertThat(resolver.normalizeRemote("HTTPS://GITHUB.COM/thoweber/dev-agent.git"))
            .isEqualTo("github.com/thoweber/dev-agent");

        // Trailing slash
        assertThat(resolver.normalizeRemote("https://github.com/thoweber/dev-agent/"))
            .isEqualTo("github.com/thoweber/dev-agent");
    }

    @Test
    @DisplayName("Given null or blank remote - returns unknown")
    void testNormalizeNullAndBlank() {
        ProjectIdResolver resolver = new ProjectIdResolver();
        assertThat(resolver.normalizeRemote("")).isEqualTo("unknown");
        assertThat(resolver.normalizeRemote("   ")).isEqualTo("unknown");
    }

    @Test
    @DisplayName("Given resolver initialized with workspace - resolves ProjectId")
    void testResolveProjectIdWithWorkspace() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        ProjectIdResolver resolver = new ProjectIdResolver(workspace);

        ProjectId projectId = resolver.resolveProjectId();
        assertThat(projectId).isNotNull();
        assertThat(projectId.value().version()).isEqualTo(3);
        assertThat(projectId).isEqualTo(ProjectId.fromCoordinate("local:" + tempDir.toRealPath()));
    }

    @Test
    @DisplayName("Given same repository accessed via different protocols or credentials - produces identical ProjectId")
    void testCredentialAndProtocolEquivalence() {
        ProjectIdResolver resolver = new ProjectIdResolver();

        String sshUrl = "git@github.com:thoweber/dev-agent.git";
        String httpsWithToken = "https://oauth2:secretToken@github.com/thoweber/dev-agent.git";
        String sshWithPort = "ssh://git@github.com:22/thoweber/dev-agent.git";

        ProjectId idSsh = ProjectId.fromCoordinate(resolver.normalizeRemote(sshUrl));
        ProjectId idHttps = ProjectId.fromCoordinate(resolver.normalizeRemote(httpsWithToken));
        ProjectId idPort = ProjectId.fromCoordinate(resolver.normalizeRemote(sshWithPort));

        assertThat(idSsh).isEqualTo(idHttps).isEqualTo(idPort);
    }

    @Test
    @DisplayName("Given complex paths and non-URL inputs - normalizeRemote sanitizes slashes and falls back")
    void testNormalizeRemoteEdgeCases() {
        ProjectIdResolver resolver = new ProjectIdResolver();

        // Leading and trailing slashes with .git
        assertThat(resolver.normalizeRemote("///org/repo///.git///"))
            .isEqualTo("org/repo");

        // Non-URL non-SCP string
        assertThat(resolver.normalizeRemote("simple-repo-identifier"))
            .isEqualTo("simple-repo-identifier");

        // Coordinate resolution
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        ProjectIdResolver workspaceResolver = new ProjectIdResolver(workspace);
        assertThat(workspaceResolver.resolveCoordinate()).startsWith("local:");
    }

    @Test
    @DisplayName("Given non-existent path - computeLocalFallback falls back to normalized absolute path")
    void testComputeLocalFallbackNonExistent() throws IOException {
        ProjectIdResolver resolver = new ProjectIdResolver();
        Path nonExistent = tempDir.resolve("sub_dir_not_on_disk");

        String coordinate = resolver.resolveCoordinate(nonExistent);
        assertThat(coordinate).isEqualTo("local:" + nonExistent.toAbsolutePath().normalize());

        // URL edge cases: password with '@', IPv6 host, uppercase .GIT, Windows path, null root
        assertThat(resolver.normalizeRemote("https://user:p@ss@github.com/org/repo.git"))
            .isEqualTo("github.com/org/repo");
        assertThat(resolver.normalizeRemote("https://[::1]:8443/org/repo.GIT"))
            .isEqualTo("[::1]/org/repo");
        assertThat(resolver.normalizeRemote("C:\\repos\\myrepo"))
            .doesNotStartWith("c/");
        assertThatThrownBy(() -> resolver.resolveCoordinate(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(resolver.normalizeRemote("https://gitlab.example.com/team/service")).isEqualTo("gitlab.example.com/team/service");
        assertThat(resolver.normalizeRemote("https://github.com:8443/org/repo.git")).isEqualTo("github.com/org/repo");
        assertThat(resolver.normalizeRemote("D:/repos/myrepo")).isEqualTo("D:/repos/myrepo");

        // Malformed URL / scheme / IPv6 / port / empty authority edge cases
        assertThat(resolver.normalizeRemote("1bad://github.com/org/repo")).isEqualTo("1bad://github.com/org/repo");
        assertThat(resolver.normalizeRemote("ht!tp://github.com/org/repo")).isEqualTo("ht!tp://github.com/org/repo");
        assertThat(resolver.normalizeRemote("https:///org/repo")).isEqualTo("https:///org/repo");
        assertThat(resolver.normalizeRemote("https://github.com/")).isEqualTo("https://github.com");
        assertThat(resolver.normalizeRemote("https://[::1/org/repo")).isEqualTo("https://[::1/org/repo");
        assertThat(resolver.normalizeRemote("https://[]/org/repo")).isEqualTo("https://[]/org/repo");
        assertThat(resolver.normalizeRemote("https://[::1]extra/org/repo")).isEqualTo("https://[::1]extra/org/repo");
        assertThat(resolver.normalizeRemote("https://[::1]:abc/org/repo")).isEqualTo("https://[::1]:abc/org/repo");
        assertThat(resolver.normalizeRemote("https://:8080/org/repo")).isEqualTo("https://:8080/org/repo");
        assertThat(resolver.normalizeRemote("https://github.com:/org/repo")).isEqualTo("https://github.com:/org/repo");
        assertThat(resolver.normalizeRemote("https://github.com:abc/org/repo")).isEqualTo("https://github.com:abc/org/repo");
        assertThat(resolver.normalizeRemote("https+ssh-1.0://[::1]/org/repo")).isEqualTo("[::1]/org/repo");
        assertThat(resolver.normalizeRemote("https://[/org/repo")).isEqualTo("https://[/org/repo");
        assertThat(resolver.normalizeRemote("ssh://")).isEqualTo("ssh:");

        // Initialized git repo with remote origin exercises probeGitRemote success branch
        SubprocessExecutor realExec = new SubprocessExecutor();
        Path gitRepo = Files.createDirectories(tempDir.resolve("real-remote-repo"));
        assertThat(realExec.execute(List.of("git", "init"), gitRepo, Duration.ofSeconds(5)).isSuccess()).isTrue();
        assertThat(realExec.execute(List.of("git", "remote", "add", "origin", "https://gitlab.example.com/team/app.git"), gitRepo, Duration.ofSeconds(5)).isSuccess()).isTrue();
        assertThat(resolver.resolveCoordinate(gitRepo)).isEqualTo("gitlab.example.com/team/app");
    }
}
