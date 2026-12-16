package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Loads declarative project Markdown guidelines configured in {@code knowledge.rules-paths}
 * (defaulting to {@code .agents/rules/**\/*.md}) within strict symlink and byte bounds (ADR-003, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class WorkspaceRulesLoader {

    private static final Logger LOG = Logger.getLogger(WorkspaceRulesLoader.class);
    private static final int MAX_RULES_CONTEXT_CHARS = 6000;
    private static final List<String> DEFAULT_RULE_PATTERNS = List.of(".agents/rules/**/*.md");

    private final DevAgentConfigLoader configLoader;
    private final WorkspaceFileScanner fileScanner;
    private final SecretRedactionFilter secretFilter;
    private final MarkdownParserService markdownParserService;

    @Inject
    public WorkspaceRulesLoader(
        DevAgentConfigLoader configLoader,
        WorkspaceFileScanner fileScanner,
        SecretRedactionFilter secretFilter,
        MarkdownParserService markdownParserService
    ) {
        this.configLoader = Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new);
        this.fileScanner = Objects.requireNonNullElseGet(fileScanner, NioWorkspaceFileScanner::new);
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
        this.markdownParserService = Objects.requireNonNullElseGet(markdownParserService, MarkdownParserService::new);
    }

    public WorkspaceRulesLoader(
        DevAgentConfigLoader configLoader,
        WorkspaceFileScanner fileScanner,
        SecretRedactionFilter secretFilter
    ) {
        this(configLoader, fileScanner, secretFilter, new MarkdownParserService());
    }

    public WorkspaceRulesLoader() {
        this(new DevAgentConfigLoader(), new NioWorkspaceFileScanner(), new SecretRedactionFilter(), new MarkdownParserService());
    }

    public String loadRulesContext(Path repoRoot) {
        Objects.requireNonNull(repoRoot, "repoRoot must not be null");
        if (!Files.isDirectory(repoRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(repoRoot)) {
            return "";
        }
        List<String> patterns = resolveRulePatterns(repoRoot);
        RepoPath canonicalRoot;
        try {
            canonicalRoot = RepoPath.of(repoRoot, repoRoot);
        } catch (RuntimeException e) {
            LOG.debugf("Could not resolve canonical root for rules loading: %s",
                secretFilter.sanitize(Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName())).value());
            return "";
        }
        List<RepoPath> matchedFiles = fileScanner.findFiles(
            canonicalRoot,
            patterns,
            WorkspaceFileScanner.DEFAULT_IGNORED_PREFIXES,
            path -> path.getFileName().toString().endsWith(".md")
        );
        StringBuilder sb = new StringBuilder();
        for (RepoPath ruleFile : matchedFiles) {
            try {
                String raw = PathGuard.readRegularFileBounded(ruleFile.toPath(), PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
                if (isApprovedForPrompt(ruleFile, raw)) {
                    String content = secretFilter.sanitize(raw).value();
                    if (sb.length() + content.length() > MAX_RULES_CONTEXT_CHARS) {
                        int remaining = MAX_RULES_CONTEXT_CHARS - sb.length();
                        if (remaining > 0) {
                            sb.append(content, 0, Math.min(remaining, content.length()));
                        }
                        break;
                    }
                    sb.append(content).append('\n');
                }
            } catch (IOException e) {
                LOG.debugf("Could not read rule file: %s",
                    secretFilter.sanitize(Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName())).value());
            }
        }
        return sb.toString().stripTrailing();
    }

    private List<String> resolveRulePatterns(Path repoRoot) {
        DevAgentConfig config = configLoader.loadForWorkspace(repoRoot);
        List<String> configured = config.knowledge().rulesPaths().orElse(List.of()).stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(pattern -> !pattern.isEmpty())
            .filter(pattern -> !pattern.toLowerCase(Locale.ROOT).contains("adr"))
            .toList();
        if (configured.isEmpty()) {
            return DEFAULT_RULE_PATTERNS;
        }
        return configured;
    }

    private boolean isApprovedForPrompt(RepoPath ruleFile, String rawContent) {
        String rel = ruleFile.relativize().toString().replace('\\', '/');
        if (!rel.startsWith(".agents/rules/learned/") && !rel.contains("/.agents/rules/learned/")) {
            return true;
        }
        List<String> statuses = markdownParserService.parse(rawContent).metadata().get("status");
        if (isNull(statuses) || statuses.size() != 1) {
            return false;
        }
        String single = statuses.getFirst();
        return nonNull(single) && "ACTIVE".equalsIgnoreCase(single.trim());
    }
}
