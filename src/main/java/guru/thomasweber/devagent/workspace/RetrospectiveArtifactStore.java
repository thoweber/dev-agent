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
import java.util.stream.Stream;

import static java.util.Objects.isNull;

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

    private final SecretRedactionFilter secretFilter;

    @Inject
    public RetrospectiveArtifactStore(SecretRedactionFilter secretFilter) {
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public RetrospectiveArtifactStore() {
        this(new SecretRedactionFilter());
    }

    public String writeLessonMarkdown(Path repoRoot, String lessonsDirRel, String safeTaskId, String markdownContent) {
        if (isNull(repoRoot) || isNull(safeTaskId) || isNull(markdownContent)) {
            return null;
        }
        String relPath = lessonsDirRel + "/" + safeTaskId + ".md";
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            Files.createDirectories(target.toPath().getParent());
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdownContent).value());
            return relPath;
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write retrospective lesson file for %s: %s", safeTaskId, e.getMessage());
            return null;
        }
    }

    public void writeProposedLearnedRule(Path repoRoot, String learnedDirRel, String slug, String markdownContent) {
        if (isNull(repoRoot) || isNull(slug) || isNull(markdownContent)) {
            return;
        }
        String relPath = learnedDirRel + "/" + slug + ".md";
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            Files.createDirectories(target.toPath().getParent());
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdownContent).value());
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write proposed learned rule %s: %s", slug, e.getMessage());
        }
    }

    public String readExistingLearnedRules(Path repoRoot, String learnedDirRel) {
        if (isNull(repoRoot)) {
            return "";
        }
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            Path learnedDir = jail.validateAndResolve(learnedDirRel);
            if (!Files.isDirectory(learnedDir, LinkOption.NOFOLLOW_LINKS)) {
                return "No existing learned rules.";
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
                return "No existing learned rules.";
            }
            return secretFilter.sanitize(sb.toString()).value();
        } catch (IOException | SecurityException _) {
            return "No existing learned rules.";
        }
    }
}
