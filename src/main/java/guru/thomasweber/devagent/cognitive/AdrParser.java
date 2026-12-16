package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.workspace.MarkdownParserService;
import guru.thomasweber.devagent.workspace.MarkdownParserService.DocumentSection;
import guru.thomasweber.devagent.workspace.MarkdownParserService.ParsedMarkdown;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.RepoPath;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.nonNull;

/**
 * Dedicated parser for Architectural Decision Records (ADRs) and declarative rules.
 * Extracts YAML frontmatter metadata, structured AST sections, and generates LangChain4j {@link TextSegment}s.
 */
@ApplicationScoped
public class AdrParser {

    private static final String METADATA_ID = "id";
    private static final String METADATA_TITLE = "title";
    private static final String METADATA_STATUS = "status";
    private static final String METADATA_SUMMARY = "summary";
    private static final String METADATA_TAGS = "tags";

    private static final Pattern STATUS_PATTERN = Pattern.compile("(?im)(?:^|[\\s*>\\-])(?:\\*\\s*)?(?:\\*\\*status:\\*\\*|\\*\\*status\\*\\*:|status:)\\s*([a-z0-9_-]+)");
    private static final Pattern ADR_ID_HEADER_PATTERN = Pattern.compile("(?i)\\b([A-Z0-9]+-\\d+)\\b");
    private static final Pattern ADR_ID_FILE_PATTERN = Pattern.compile("(?i)^([A-Z0-9]+-\\d+)(?:-.*)?\\.md$");
    private static final Pattern ADR_TAG_PATTERN = Pattern.compile("(?i)(?:^|/)adrs?(?:/|[-_.]|$)");
    private static final Pattern RULE_TAG_PATTERN = Pattern.compile("(?i)(?:^|/)rules?(?:/|[-_.]|$)");

    private final MarkdownParserService markdownParserService;

    @Inject
    public AdrParser(MarkdownParserService markdownParserService) {
        this.markdownParserService = markdownParserService;
    }

    public AdrParser() {
        this(new MarkdownParserService());
    }

    /**
     * Parses an architectural record directly from disk using a verified {@link RepoPath}.
     *
     * @param repoPath verified repository path
     * @return structured ArchitecturalRecord
     */
    public ArchitecturalRecord parseRecord(RepoPath repoPath) {
        try {
            String content = PathGuard.readRegularFileBounded(repoPath.toPath(), PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            return parseRecord(repoPath, content);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read record at " + repoPath.toPath(), e);
        }
    }

    /**
     * Parses an architectural record from raw markdown content and its associated {@link RepoPath}.
     *
     * @param repoPath verified repository path
     * @param content raw markdown document content
     * @return structured ArchitecturalRecord
     */
    public ArchitecturalRecord parseRecord(RepoPath repoPath, String content) {
        String fileName = repoPath.toPath().getFileName().toString();
        String nameWithoutExt = stripMarkdownExtension(fileName);

        ParsedMarkdown parsed = markdownParserService.parse(content);

        String title = deriveTitle(parsed, nameWithoutExt);
        String id = deriveId(parsed, fileName, title, nameWithoutExt);
        String rel = repoPath.relativize().toString().replace('\\', '/');
        boolean isLearnedRule = rel.startsWith(".agents/rules/learned/") || rel.contains("/.agents/rules/learned/");
        String status = deriveStatus(parsed, content, isLearnedRule);
        String summary = deriveSummary(parsed, title);
        List<String> tags = deriveTags(repoPath, parsed);

        return ArchitecturalRecord.builder()
            .id(id)
            .title(title)
            .status(status)
            .tags(tags)
            .path(repoPath)
            .summary(summary)
            .content(content)
            .build();
    }

    private String deriveStatus(ParsedMarkdown parsed, String content, boolean isLearnedRule) {
        List<String> statuses = parsed.metadata().get(METADATA_STATUS);
        if (nonNull(statuses) && statuses.size() > 1) {
            return "CONFLICTING";
        }
        Optional<String> status = getFirstMetadata(parsed.metadata(), METADATA_STATUS);
        if (status.isEmpty()) {
            if (isLearnedRule) {
                return "UNSPECIFIED";
            }
            Matcher statusMatcher = STATUS_PATTERN.matcher(content);
            if (statusMatcher.find()) {
                return statusMatcher.group(1).trim();
            }
            return "Active";
        }
        return status.get().trim();
    }

    private String deriveSummary(ParsedMarkdown parsed, String title) {
        String summary = getFirstMetadata(parsed.metadata(), METADATA_SUMMARY)
            .or(() -> parsed.sections().stream()
                .filter(s -> "Summary".equalsIgnoreCase(s.heading()) || "Context".equalsIgnoreCase(s.heading()))
                .map(DocumentSection::content)
                .findFirst())
            .orElse("");
        if (summary.isBlank()) {
            return parsed.sections().stream()
                .map(DocumentSection::content)
                .flatMap(String::lines)
                .map(String::trim)
                .filter(line -> !line.isBlank() && !line.toLowerCase(Locale.ROOT).startsWith("status:"))
                .findFirst()
                .orElse(title);
        }
        return summary;
    }

    private List<String> deriveTags(RepoPath repoPath, ParsedMarkdown parsed) {
        List<String> tags = new ArrayList<>();
        if (parsed.metadata().containsKey(METADATA_TAGS)) {
            tags.addAll(parsed.metadata().get(METADATA_TAGS));
        }
        String rel = repoPath.relativize().toString().replace('\\', '/');
        if (ADR_TAG_PATTERN.matcher(rel).find()) {
            tags.add("adr");
        }
        if (RULE_TAG_PATTERN.matcher(rel).find()) {
            tags.add("rule");
        }
        return tags.stream().distinct().toList();
    }

    /**
     * Splits an ADR or rule document into searchable LangChain4j {@link TextSegment} chunks.
     *
     * @param filePath path to the file (optional)
     * @param rawContent raw markdown content
     * @return list of segmented text chunks with metadata
     */
    public List<TextSegment> parseSegments(String rawContent) {
        return parseSegmentsInternal(Objects.toString(rawContent, ""), "unknown.md", "");
    }

    public List<TextSegment> parseSegments(Path filePath, String rawContent) {
        Objects.requireNonNull(filePath, "filePath must not be null");
        String fileName = "unknown.md";
        if (nonNull(filePath.getFileName())) {
            fileName = filePath.getFileName().toString();
        }
        return parseSegmentsInternal(Objects.requireNonNull(rawContent, "rawContent must not be null"), fileName, filePath.toString());
    }

    private List<TextSegment> parseSegmentsInternal(String rawContent, String fileName, String metadataPath) {
        if (rawContent.isBlank()) {
            return Collections.emptyList();
        }

        ParsedMarkdown parsed = markdownParserService.parse(rawContent);
        String nameWithoutExt = stripMarkdownExtension(fileName);

        String title = deriveTitle(parsed, nameWithoutExt);
        String docId = deriveId(parsed, fileName, title, nameWithoutExt);

        List<TextSegment> segments = new ArrayList<>();
        for (DocumentSection section : parsed.sections()) {
            Map<String, Object> metadata = new HashMap<>();
            metadata.put("path", metadataPath);
            metadata.put(METADATA_ID, docId);
            metadata.put(METADATA_TITLE, title);
            metadata.put("section", section.heading());

            String segmentBody = String.format("[%s - %s] %s%n%s", docId, title, section.heading(), section.content());
            segments.add(TextSegment.from(segmentBody, new Metadata(metadata)));
        }
        return segments;
    }

    private static String stripMarkdownExtension(String fileName) {
        if (fileName.endsWith(".md")) {
            return fileName.substring(0, fileName.length() - 3);
        }
        return fileName;
    }

    private String deriveTitle(ParsedMarkdown parsed, String fallback) {
        return getFirstMetadata(parsed.metadata(), METADATA_TITLE)
            .orElseGet(() -> parsed.sections().stream()
                .map(DocumentSection::heading)
                .filter(h -> !"Preamble".equalsIgnoreCase(h))
                .findFirst()
                .orElse(fallback));
    }

    private String deriveId(ParsedMarkdown parsed, String fileName, String title, String nameWithoutExt) {
        Optional<String> id = getFirstMetadata(parsed.metadata(), METADATA_ID);
        if (id.isPresent()) {
            return id.get();
        }
        Matcher fileIdMatcher = ADR_ID_FILE_PATTERN.matcher(fileName);
        if (fileIdMatcher.find()) {
            return fileIdMatcher.group(1);
        }
        Matcher headerIdMatcher = ADR_ID_HEADER_PATTERN.matcher(title);
        if (headerIdMatcher.find()) {
            return headerIdMatcher.group(1);
        }
        return nameWithoutExt;
    }

    private static Optional<String> getFirstMetadata(Map<String, List<String>> metadata, String key) {
        List<String> values = metadata.get(key);
        if (nonNull(values) && !values.isEmpty()) {
            String first = values.getFirst();
            if (nonNull(first) && !first.isBlank()) {
                return Optional.of(first.trim());
            }
        }
        return Optional.empty();
    }
}
