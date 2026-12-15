package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.RuleOutcome;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;

/**
 * Panache entity persisting unified pre-push and post-push retrospective learning outcomes (ADR-012, ADR-017).
 */
@Entity
@Table(
    name = "lesson_retrospectives",
    uniqueConstraints = @UniqueConstraint(name = "uk_lesson_project_task", columnNames = { "project_id", "task_id" })
)
@RegisterForReflection
public class LessonRetrospectiveEntity extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "project_id", nullable = false, length = 128)
    public String projectId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "task_run_id", nullable = false, foreignKey = @ForeignKey(name = "fk_lesson_task_run"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    public TaskRunEntity taskRun;

    @Column(name = "task_id", nullable = false, length = 128)
    public String taskId;

    @Column(name = "pr_number")
    public Integer prNumber;

    @Column(name = "first_candidate_sha", nullable = false, length = 64)
    public String firstCandidateSha;

    @Column(name = "initial_pr_sha", nullable = false, length = 64)
    public String initialPrSha;

    @Column(name = "final_commit_sha", nullable = false, length = 64)
    public String finalCommitSha;

    @Column(name = "internal_review_turns", nullable = false)
    public int internalReviewTurns;

    @Column(name = "remote_remediation_turns", nullable = false)
    public int remoteRemediationTurns;

    @Column(name = "generalizable", nullable = false)
    public boolean generalizable;

    @Column(name = "root_cause_category", nullable = false, length = 64)
    public String rootCauseCategory;

    @Column(name = "trigger_source", length = 128)
    public String triggerSource;

    @Column(name = "affected_paths", length = 512)
    public String affectedPaths;

    @Enumerated(EnumType.STRING)
    @Column(name = "rule_outcome", nullable = false, length = 32)
    public RuleOutcome ruleOutcome;

    @Column(name = "target_rule_slug", length = 255)
    public String targetRuleSlug;

    @Column(name = "lesson_markdown_path", length = 512)
    public String lessonMarkdownPath;

    @Column(name = "bm25_retrieval_count", nullable = false)
    public int bm25RetrievalCount;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    @Column(name = "reviewed_at")
    public Instant reviewedAt;

    public static LessonRetrospectiveEntity findByProjectAndTask(String projectId, String taskId) {
        return find("projectId = ?1 and taskId = ?2", projectId, taskId).firstResult();
    }
}
