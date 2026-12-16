package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.cache.CacheResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Cached Gatekeeper service memoizing deterministic invariant evaluations backed by Caffeine (ADR-009).
 */
@ApplicationScoped
public class ArchitectGatekeeper {

    private static final Logger LOG = Logger.getLogger(ArchitectGatekeeper.class);
    private static final Pattern DELIMITER_TAG_PATTERN = Pattern.compile(
        "(?i)</?(target_content|evaluation_data|remediation_diff|remediation_dossier|existing_learned_rules|rules_context|retrieved_adrs|framework_guidance|user_story|step_instruction)>"
    );

    private final UniversalArchitectGatekeeperAiService gatekeeperAiService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public ArchitectGatekeeper(
        UniversalArchitectGatekeeperAiService gatekeeperAiService,
        SecretRedactionFilter secretFilter
    ) {
        this.gatekeeperAiService = gatekeeperAiService;
        this.secretFilter = secretFilter;
    }

    public ArchitectGatekeeper(UniversalArchitectGatekeeperAiService gatekeeperAiService) {
        this(gatekeeperAiService, new SecretRedactionFilter());
    }

    @CacheResult(cacheName = "architect-verdicts", keyGenerator = GatekeeperCacheKeyGenerator.class)
    public GateVerdict evaluate(String targetContent, String retrievedAdrs) {
        String safeTarget = sanitizePromptData(targetContent);
        String safeAdrs = sanitizePromptData(retrievedAdrs);
        LOG.debugf("Evaluating gatekeeper invariants (targetChars=%d, adrChars=%d)", safeTarget.length(), safeAdrs.length());
        return gatekeeperAiService.evaluate(safeTarget, safeAdrs);
    }

    @CacheResult(cacheName = "architect-verdicts", keyGenerator = GatekeeperCacheKeyGenerator.class)
    public GateVerdict evaluate(String targetContent, List<ArchitecturalRecord> records) {
        String safeTarget = sanitizePromptData(targetContent);
        String safeAdrs = sanitizePromptData(formatRecords(records));
        LOG.debugf("Evaluating gatekeeper invariants (targetChars=%d, recordCount=%d)", safeTarget.length(), records.size());
        return gatekeeperAiService.evaluate(safeTarget, safeAdrs);
    }

    public PostMortemVerdict conductPostMortem(
        String remediationDiff,
        String remediationDossier,
        String existingLearnedRules
    ) {
        String safeDiff = sanitizePromptData(remediationDiff);
        String safeDossier = sanitizePromptData(remediationDossier);
        String safeExistingRules = sanitizePromptData(existingLearnedRules);
        LOG.debugf("Conducting retrospective post-mortem (diffChars=%d, dossierChars=%d)", safeDiff.length(), safeDossier.length());
        return gatekeeperAiService.conductPostMortem(safeDiff, safeDossier, safeExistingRules);
    }

    private String sanitizePromptData(String raw) {
        return sanitizeXmlPromptData(raw, secretFilter);
    }

    static String sanitizeXmlPromptData(String raw, SecretRedactionFilter filter) {
        if (raw.isEmpty()) {
            return raw;
        }
        String scrubbed = filter.sanitize(raw).value();
        return DELIMITER_TAG_PATTERN.matcher(scrubbed).replaceAll(match -> "&lt;" + match.group().substring(1));
    }

    private static String formatRecords(List<ArchitecturalRecord> records) {
        if (records.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("### RETRIEVED ARCHITECTURAL DECISIONS & RULES:%n"));
        for (ArchitecturalRecord rec : records) {
            sb.append(String.format("- [%s] %s (Status: %s)%n", rec.id(), rec.title(), rec.status()));
            if (!rec.summary().isBlank()) {
                sb.append(String.format("  Summary: %s%n", rec.summary().strip()));
            }
            if (!rec.content().isBlank()) {
                sb.append(String.format("  Content: %s%n", rec.content().strip()));
            }
        }
        return sb.toString();
    }
}
