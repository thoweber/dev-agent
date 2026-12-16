package guru.thomasweber.devagent.workspace;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Outbound workspace adapter responsible for bounded, jail-validated filesystem reads/writes
 * of retrospective lesson files and proposed learned rules (ADR-003, ADR-015, ADR-017).
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectiveArtifactStore {

    private static final Logger LOG = Logger.getLogger(RetrospectiveArtifactStore.class);
    private static final int MAX_LEARNED_RULES_READ = 20;
    private static final int MAX_LEARNED_RULE_BYTES = 4096;
    private static final String NO_LEARNED_RULES_MESSAGE = "No existing learned rules.";
    private static final String REPO_ROOT_REQUIRED = "repoRoot must not be null";

    private final SecretRedactionFilter secretFilter;

    @Inject
    public RetrospectiveArtifactStore(SecretRedactionFilter secretFilter) {
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public RetrospectiveArtifactStore() {
        this(new SecretRedactionFilter());
    }

    public Optional<String> writeLessonMarkdown(Path repoRoot, String lessonsDirRel, String safeTaskId, String markdownContent) {
        Objects.requireNonNull(repoRoot, REPO_ROOT_REQUIRED);
        Objects.requireNonNull(lessonsDirRel, "lessonsDirRel must not be null");
        Objects.requireNonNull(safeTaskId, "safeTaskId must not be null");
        Objects.requireNonNull(markdownContent, "markdownContent must not be null");
        String relPath = Path.of(lessonsDirRel, safeTaskId + ".md").toString().replace('\\', '/');
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            ensureParentDir(target);
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdownContent).value());
            return Optional.of(relPath);
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write retrospective lesson file for %s: %s", safeTaskId, e.getMessage());
            return Optional.empty();
        }
    }

    public void writeProposedLearnedRule(Path repoRoot, String learnedDirRel, String slug, String markdownContent) {
        Objects.requireNonNull(repoRoot, REPO_ROOT_REQUIRED);
        Objects.requireNonNull(learnedDirRel, "learnedDirRel must not be null");
        Objects.requireNonNull(slug, "slug must not be null");
        Objects.requireNonNull(markdownContent, "markdownContent must not be null");
        String relPath = Path.of(learnedDirRel, slug + ".md").toString().replace('\\', '/');
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            ensureParentDir(target);
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdownContent).value());
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write proposed learned rule %s: %s", slug, e.getMessage());
        }
    }

    private static void ensureParentDir(RepoPath target) throws IOException {
        Path parent = target.toPath().getParent();
        if (Objects.nonNull(parent)) {
            Files.createDirectories(parent);
        }
    }

    public String readExistingLearnedRules(Path repoRoot, String learnedDirRel) {
        Objects.requireNonNull(repoRoot, REPO_ROOT_REQUIRED);
        Objects.requireNonNull(learnedDirRel, "learnedDirRel must not be null");
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            Path learnedDir = jail.validateAndResolve(learnedDirRel);
            if (!Files.isDirectory(learnedDir, LinkOption.NOFOLLOW_LINKS)) {
                return NO_LEARNED_RULES_MESSAGE;
            }
            StringBuilder sb = new StringBuilder();
            try (Stream<Path> files = Files.list(learnedDir)) {
                List<Path> sorted = files
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .limit(MAX_LEARNED_RULES_READ)
                    .toList();
                for (Path file : sorted) {
                    sb.append("## ").append(file.getFileName()).append('\n');
                    sb.append(PathGuard.readRegularFileBounded(file, MAX_LEARNED_RULE_BYTES)).append('\n');
                }
            }
            if (sb.isEmpty()) {
                return NO_LEARNED_RULES_MESSAGE;
            }
            return secretFilter.sanitize(sb.toString()).value();
        } catch (IOException | SecurityException _) {
            return NO_LEARNED_RULES_MESSAGE;
        }
    }
}
