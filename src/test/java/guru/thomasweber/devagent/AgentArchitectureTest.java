package guru.thomasweber.devagent;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.properties.HasName;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import dev.langchain4j.agent.tool.Tool;
import guru.thomasweber.devagent.cli.LogsCommand;
import guru.thomasweber.devagent.cli.MetricsCommand;
import guru.thomasweber.devagent.cli.StatusCommand;
import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.remote.GitHubJobLogDownloader;
import guru.thomasweber.devagent.remote.RemoteClientFactory;
import guru.thomasweber.devagent.remote.RemoteDeliveryOrchestrator;
import guru.thomasweber.devagent.remote.VerifiedBranchPublisher;
import guru.thomasweber.devagent.spi.build.BackendBuildSystem;
import guru.thomasweber.devagent.spi.build.FrontendBuildSystem;
import guru.thomasweber.devagent.spi.build.MavenOutputParser;
import guru.thomasweber.devagent.spi.framework.BackendFrameworkConvention;
import guru.thomasweber.devagent.spi.framework.FrontendFrameworkConvention;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.DetachedWorkerLauncher;
import guru.thomasweber.devagent.workspace.DigestUtils;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.rest.client.reactive.QuarkusRestClientBuilder;
import io.quarkus.runtime.annotations.RegisterForReflection;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.Entity;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;

import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.constructors;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * ArchUnit architecture governance verifying native GraalVM Mandrel compliance and CDI scoping.
 */
@AnalyzeClasses(packages = "guru.thomasweber.devagent")
public class AgentArchitectureTest {

    @ArchTest
    public static final ArchRule toolsMustBeApplicationScoped =
        methods()
            .that().areAnnotatedWith(Tool.class)
            .should().beDeclaredInClassesThat().areAnnotatedWith(ApplicationScoped.class)
            .allowEmptyShould(true);

    @ArchTest
    public static final ArchRule toolsMustRegisterReflection =
        methods()
            .that().areAnnotatedWith(Tool.class)
            .should().beDeclaredInClassesThat().areAnnotatedWith(RegisterForReflection.class)
            .allowEmptyShould(true)
            .as("All @Tool beans must carry @RegisterForReflection for GraalVM Mandrel native compliance");

    @ArchTest
    public static final ArchRule recordsAndEntitiesMustRegisterReflection =
        classes()
            .that().resideInAnyPackage("..model..", "..entity..", "..remote..", "..gui..")
            .and().areTopLevelClasses()
            .and().areNotInterfaces()
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().beAnnotatedWith(RegisterForReflection.class);

    @ArchTest
    public static final ArchRule entitiesMustNotBeAccessedOutsideTheirPackage =
        classes()
            .that().areAnnotatedWith(Entity.class)
            .should().onlyBeAccessed().byClassesThat().resideInAPackage("guru.thomasweber.devagent.entity..");

    private static final DescribedPredicate<JavaClass> REMOTE_TRANSFER_TYPES =
        new DescribedPredicate<>("be remote transfer DTOs or @RegisterRestClient interfaces") {
            @Override
            public boolean test(JavaClass javaClass) {
                String name = javaClass.getName();
                return javaClass.getSimpleName().endsWith("Dtos")
                    || javaClass.getSimpleName().endsWith("Dto")
                    || name.contains("Dtos$")
                    || javaClass.isAnnotatedWith(RegisterRestClient.class);
            }
        };

    @ArchTest
    public static final ArchRule domainModelsMustNotDependOnBoundaryAdapters =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.model..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().dependOnClassesThat().resideInAnyPackage(
                "guru.thomasweber.devagent.entity..",
                "guru.thomasweber.devagent.remote..",
                "guru.thomasweber.devagent.cli..",
                "guru.thomasweber.devagent.gui..",
                "jakarta.persistence..",
                "jakarta.ws.rs..",
                "org.eclipse.microprofile.rest.client..",
                "picocli..",
                "com.fasterxml.jackson.databind.."
            )
            .as("Domain models must remain independent of boundary adapters and transport frameworks (ADR-014)");

    @ArchTest
    public static final ArchRule cognitiveCoreMustNotDependOnAdapters =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.cognitive..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().dependOnClassesThat().resideInAnyPackage(
                "guru.thomasweber.devagent.remote..",
                "guru.thomasweber.devagent.entity..",
                "guru.thomasweber.devagent.cli..",
                "guru.thomasweber.devagent.gui.."
            )
            .as("Cognitive core must remain independent of inbound CLI/UI and outbound persistence/remote adapters (ADR-015)");

    @ArchTest
    public static final ArchRule remoteTransferDtosAndClientsMustStayQuarantined =
        classes()
            .that().resideInAPackage("guru.thomasweber.devagent.remote..")
            .and(REMOTE_TRANSFER_TYPES)
            .should().onlyBeAccessed().byClassesThat().resideInAPackage("guru.thomasweber.devagent.remote..")
            .as("Remote wire DTOs and REST/GraphQL clients must remain quarantined to remote boundary adapters (ADR-014)");

    @ArchTest
    public static final ArchRule testMethodsMustNotBeAnnotatedWithTransactional =
        methods()
            .that().areAnnotatedWith(Test.class)
            .or().areAnnotatedWith(ParameterizedTest.class)
            .or().areAnnotatedWith(RepeatedTest.class)
            .or().areAnnotatedWith(BeforeEach.class)
            .or().areAnnotatedWith(AfterEach.class)
            .or().areAnnotatedWith(BeforeAll.class)
            .or().areAnnotatedWith(AfterAll.class)
            .should().notBeAnnotatedWith(Transactional.class);

    private static final DescribedPredicate<JavaClass> CONTAIN_TEST_OR_LIFECYCLE_METHODS =
        new DescribedPredicate<>("contain test or lifecycle methods or end with Test/IT") {
            @Override
            public boolean test(JavaClass javaClass) {
                return javaClass.getMethods().stream().anyMatch(m ->
                    m.isAnnotatedWith(Test.class)
                        || m.isAnnotatedWith(ParameterizedTest.class)
                        || m.isAnnotatedWith(RepeatedTest.class)
                        || m.isAnnotatedWith(BeforeEach.class)
                        || m.isAnnotatedWith(AfterEach.class)
                        || m.isAnnotatedWith(BeforeAll.class)
                        || m.isAnnotatedWith(AfterAll.class)
                ) || javaClass.getSimpleName().endsWith("Test") || javaClass.getSimpleName().endsWith("IT");
            }
        };

    @ArchTest
    public static final ArchRule testClassesMustNotBeAnnotatedWithTransactional =
        classes()
            .that(CONTAIN_TEST_OR_LIFECYCLE_METHODS)
            .should().notBeAnnotatedWith(Transactional.class);

    @ArchTest
    public static final ArchRule testsMustNotUseReflectionToBypassEncapsulation =
        noClasses()
            .that().haveSimpleNameEndingWith("Test")
            .or().haveSimpleNameEndingWith("IT")
            .or().resideInAPackage("..testutil..")
            .should().callMethodWhere(JavaCall.Predicates.target(
                HasName.Predicates.name("setAccessible")
                    .or(HasName.Predicates.name("getDeclaredField"))
                    .or(HasName.Predicates.name("getDeclaredMethod"))
                    .or(HasName.Predicates.name("getDeclaredConstructor"))
            ))
            .orShould().callMethod(Method.class, "invoke", Object.class, Object[].class)
            .as("Test classes must practice black-box behavioral verification without reflection bypasses");

    @ArchTest
    public static final ArchRule recordsWithFourOrMoreFieldsMustProvideBuilder =
        classes()
            .that().areRecords()
            .and().resideInAPackage("guru.thomasweber.devagent..")
            .and(new DescribedPredicate<>("have 4 or more record components") {
                @Override
                public boolean test(JavaClass javaClass) {
                    long componentFields = javaClass.getFields().stream()
                        .filter(f -> !f.getModifiers().contains(JavaModifier.STATIC))
                        .count();
                    return componentFields >= 4;
                }
            })
            .should(new ArchCondition<>("provide builder() and toBuilder() methods") {
                @Override
                public void check(JavaClass javaClass, ConditionEvents events) {
                    boolean hasBuilder = javaClass.getMethods().stream()
                        .anyMatch(m -> m.getName().equals("builder") && m.getRawParameterTypes().isEmpty());
                    boolean hasToBuilder = javaClass.getMethods().stream()
                        .anyMatch(m -> m.getName().equals("toBuilder") && m.getRawParameterTypes().isEmpty());
                    if (!hasBuilder || !hasToBuilder) {
                        String message = String.format("Record %s has 4+ components but lacks builder() / toBuilder()", javaClass.getName());
                        events.add(SimpleConditionEvent.violated(javaClass, message));
                    }
                }
            })
            .as("Records with 4 or more fields must provide @Builder(toBuilder = true)");

    @ArchTest
    public static final ArchRule statusAndLogsCommandsMustNotAccessPersistenceOrJpa =
        noClasses()
            .that().areAssignableTo(StatusCommand.class)
            .or().areAssignableTo(LogsCommand.class)
            .or().areAssignableTo(MetricsCommand.class)
            .should().dependOnClassesThat().resideInAnyPackage(
                "guru.thomasweber.devagent.entity..",
                "guru.thomasweber.devagent.remote..",
                "jakarta.persistence..",
                "javax.sql.."
            )
            .as("Read-only telemetry CLI commands must read state.json without opening JDBC/JPA or remote client connections (ADR-006)");

    @ArchTest
    public static final ArchRule productionProcessLaunchesMustBeEncapsulated =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .and().doNotHaveFullyQualifiedName(SubprocessExecutor.class.getName())
            .and().doNotHaveFullyQualifiedName(DetachedWorkerLauncher.class.getName())
            .should().callConstructor(ProcessBuilder.class, String[].class)
            .orShould().callConstructor(ProcessBuilder.class, List.class)
            .orShould().callMethod(Runtime.class, "exec", String[].class)
            .orShould().callMethod(Runtime.class, "exec", String.class)
            .as("Only SubprocessExecutor and DetachedWorkerLauncher may launch external OS processes");

    @ArchTest
    public static final ArchRule remoteHttpTransportsMustBeContainedInApprovedAdapters =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .and().doNotHaveFullyQualifiedName(RemoteClientFactory.class.getName())
            .and().doNotHaveFullyQualifiedName(GitHubJobLogDownloader.class.getName())
            .should().callMethod(QuarkusRestClientBuilder.class, "newBuilder")
            .orShould().callMethod(HttpClient.class, "newBuilder")
            .orShould().callMethod(HttpClient.class, "newHttpClient")
            .as("Outbound HTTP/REST clients must only be constructed inside RemoteClientFactory or GitHubJobLogDownloader (ADR-014/ADR-015)");

    @ArchTest
    public static final ArchRule productionClassesMustNotUseCatchAllHelperNames =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .and().doNotHaveFullyQualifiedName(DigestUtils.class.getName())
            .should().haveSimpleNameEndingWith("Helper")
            .orShould().haveSimpleNameEndingWith("Support")
            .orShould().haveSimpleNameEndingWith("Utils")
            .orShould().haveSimpleNameEndingWith("Util")
            .as("Catch-all *Helper/*Support/*Utils classes are prohibited; extract cohesive domain-named beans (ADR-015)");

    @ArchTest
    public static final ArchRule inboundCliAdaptersMustNotDependOnRemoteAdapters =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.cli..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().dependOnClassesThat().resideInAPackage("guru.thomasweber.devagent.remote..")
            .as("Inbound CLI commands must orchestrate through workspace executors rather than calling remote adapters directly (ADR-015)");

    @ArchTest
    public static final ArchRule applicationBeanConstructorsMustStayLean =
        constructors()
            .that().areDeclaredInClassesThat().areAnnotatedWith(ApplicationScoped.class)
            .should(new ArchCondition<>("declare at most 10 constructor parameters") {
                @Override
                public void check(JavaConstructor constructor, ConditionEvents events) {
                    int paramCount = constructor.getRawParameterTypes().size();
                    if (paramCount > 10) {
                        events.add(SimpleConditionEvent.violated(
                            constructor,
                            String.format(
                                "Constructor %s has %d parameters (>10); decompose collaborating responsibilities (ADR-015)",
                                constructor.getFullName(),
                                paramCount
                            )
                        ));
                    }
                }
            })
            .as("CDI @ApplicationScoped bean constructors must not exceed 10 parameters (ADR-015)");

    @ArchTest
    public static final ArchRule jpaEntitiesMustHaveIntegrationTests =
        classes()
            .that().areAnnotatedWith(Entity.class)
            .should(new ArchCondition<>("be verified by a companion *IT integration test in entity package") {
                @Override
                public void check(JavaClass entityClass, ConditionEvents events) {
                    boolean exercisedByIt = entityClass.getAccessesToSelf().stream()
                        .map(JavaAccess::getOriginOwner)
                        .anyMatch(origin -> origin.getPackageName().startsWith("guru.thomasweber.devagent.entity")
                            && origin.getSimpleName().endsWith("IT"));
                    if (!exercisedByIt) {
                        events.add(SimpleConditionEvent.violated(
                            entityClass,
                            String.format(
                                "JPA @Entity %s must be exercised by a *IT test in guru.thomasweber.devagent.entity",
                                entityClass.getName()
                            )
                        ));
                    }
                }
            })
            .as("Every JPA @Entity must be verified by an integration test (*IT) using programmatic transactions");

    @ArchTest
    public static final ArchRule remoteRemediationLoopsMustPublishViaVerifiedBranchPublisher =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.remote..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .and().doNotHaveFullyQualifiedName(VerifiedBranchPublisher.class.getName())
            .and().doNotHaveFullyQualifiedName(RemoteDeliveryOrchestrator.class.getName())
            .should().callMethod(GitWorktreeService.class, "commitChanges", Path.class, String.class)
            .orShould().callMethod(GitWorktreeService.class, "pushBranch", Path.class, String.class)
            .as("Remote remediation loops must commit and push exclusively through VerifiedBranchPublisher with rollback protection (ADR-015)");

    @ArchTest
    public static final ArchRule aiServicesMustHaveRealQuarkusProxyIntegrationTest =
        classes()
            .that().areAnnotatedWith(RegisterAiService.class)
            .should(new ArchCondition<>("be injected cleanly without @InjectMock in at least one @QuarkusTest *IT class") {
                @Override
                public void check(JavaClass aiServiceClass, ConditionEvents events) {
                    boolean verifiedByRealProxy = aiServiceClass.getDirectDependenciesToSelf().stream()
                        .map(Dependency::getOriginClass)
                        .filter(origin -> origin.getSimpleName().endsWith("IT"))
                        .filter(origin -> origin.isAnnotatedWith(QuarkusTest.class))
                        .flatMap(origin -> origin.getAllFields().stream())
                        .anyMatch(field -> field.getRawType().equals(aiServiceClass)
                            && field.isAnnotatedWith(Inject.class)
                            && !field.isAnnotatedWith(InjectMock.class));
                    if (!verifiedByRealProxy) {
                        events.add(SimpleConditionEvent.violated(
                            aiServiceClass,
                            String.format(
                                "AiService %s must have an @QuarkusTest *IT injecting the real proxy without @InjectMock",
                                aiServiceClass.getName()
                            )
                        ));
                    }
                }
            })
            .as("Every @RegisterAiService must be verified via real Quarkus-LangChain4j proxy wiring in an L2 *IT");

    @ArchTest
    public static final ArchRule concreteSpiImplementationsMustNotBeAccessedDirectly =
        noClasses()
            .that().resideOutsideOfPackage("guru.thomasweber.devagent.spi..")
            .and().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveNameNotMatching(".*(Test|IT)(\\$.*)?$")
            .should().dependOnClassesThat(
                new DescribedPredicate<>("be concrete SPI implementations or build-tool parsers") {
                    @Override
                    public boolean test(JavaClass javaClass) {
                        if (javaClass.isInterface()) {
                            return false;
                        }
                        return javaClass.isAssignableTo(BackendBuildSystem.class)
                            || javaClass.isAssignableTo(FrontendBuildSystem.class)
                            || javaClass.isAssignableTo(BackendFrameworkConvention.class)
                            || javaClass.isAssignableTo(FrontendFrameworkConvention.class)
                            || javaClass.isAssignableTo(MavenOutputParser.class);
                    }
                }
            )
            .as("Production classes outside spi/ must depend solely on SPI interfaces, never concrete build/framework implementations (ADR-002)");

    @ArchTest
    public static final ArchRule cognitiveCoreMustNotInvokeSystemOutOrSystemErr =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.cognitive..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().accessField(System.class, "out")
            .orShould().accessField(System.class, "err")
            .as("Cognitive services must emit typed UI events rather than writing directly to System.out/System.err (ADR-016)");

    @ArchTest
    public static final ArchRule cognitiveCoreMustNotInvokeSystemConsole =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.cognitive..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().callMethod(System.class, "console")
            .as("Cognitive services must delegate interactive confirmation to CLI adapters rather than calling System.console() (ADR-016)");

    @ArchTest
    public static final ArchRule workspaceAdaptersMustNotDependOnCognitiveCore =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent.workspace..")
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().dependOnClassesThat().resideInAPackage("guru.thomasweber.devagent.cognitive..")
            .as("Outbound workspace adapters must not depend on cognitive application core (ADR-015)");

    @ArchTest
    public static final ArchRule uiEventsMustBeImmutableRecordsInModel =
        classes()
            .that().implement(UiEvent.class)
            .should().resideInAPackage("guru.thomasweber.devagent.model")
            .andShould().beRecords()
            .andShould().beAnnotatedWith(RegisterForReflection.class)
            .as("Typed UI events must be immutable @RegisterForReflection records in model/ (ADR-016)");

    private static final DescribedPredicate<JavaConstructorCall> OBJECT_MAPPER_CONSTRUCTOR =
        new DescribedPredicate<>("call ObjectMapper or subclass constructor") {
            @Override
            public boolean test(JavaConstructorCall call) {
                return call.getTargetOwner().isAssignableTo(ObjectMapper.class);
            }
        };

    @ArchTest
    public static final ArchRule productionAndIntegrationClassesMustInjectObjectMapper =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveNameNotMatching(".*(Test|Mother|Fixture|Assert)(\\$.*)?$")
            .should().callConstructorWhere(OBJECT_MAPPER_CONSTRUCTOR)
            .orShould().callMethod(JsonMapper.class, "builder")
            .orShould().callMethod(JsonMapper.class, "builder", JsonFactory.class)
            .as("Production beans and @QuarkusTest *IT suites must inject CDI ObjectMapper rather than instantiating ObjectMapper/JsonMapper directly");

    @ArchTest
    public static final ArchRule unitTestsMustReuseJacksonTestFixture =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().doNotHaveFullyQualifiedName(JacksonTestFixture.class.getName())
            .should().callConstructorWhere(OBJECT_MAPPER_CONSTRUCTOR)
            .orShould().callMethod(JsonMapper.class, "builder")
            .orShould().callMethod(JsonMapper.class, "builder", JsonFactory.class)
            .as("Non-CDI unit tests must obtain configured ObjectMapper instances from JacksonTestFixture rather than calling new ObjectMapper()");

    @ArchTest
    public static final ArchRule uiEventProducersMustFireCdiEventsDirectly =
        noClasses()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveNameNotMatching(".*(Test|IT|Fixture)(\\$.*)?$")
            .and().haveNameNotMatching(".*UiEvent(Publisher|Dispatcher)(\\$.*)?$")
            .and().resideOutsideOfPackage("guru.thomasweber.devagent.gui..")
            .should().dependOnClassesThat(
                HasName.Predicates.nameEndingWith("UiEventPublisher")
                    .or(HasName.Predicates.nameEndingWith("UiEventDispatcher"))
            )
            .as("Event producers must fire CDI Event<UiEvent> directly rather than depending on a UiEventPublisher/UiEventDispatcher wrapper (ADR-016)");

    @ArchTest
    public static final ArchRule cognitiveOrchestratorMustDelegateWorkspaceAndPlanningPlumbing =
        noClasses()
            .that().areAssignableTo(CognitiveTddPipeline.class)
            .should().dependOnClassesThat().resideInAnyPackage("com.fasterxml.jackson..")
            .orShould().dependOnClassesThat().haveSimpleNameEndingWith("BackendBuildService")
            .orShould().dependOnClassesThat().haveSimpleNameEndingWith("GitWorktreeService")
            .orShould().dependOnClassesThat().haveSimpleNameEndingWith("PreCommitGateService")
            .orShould().dependOnClassesThat().haveSimpleNameEndingWith("CognitiveContextLoader")
            .as("CognitiveTddPipeline must consume pre-loaded CognitiveContext in PipelineRequest and delegate planning/build/git plumbing (ADR-015)");

    @ArchTest
    public static final ArchRule productionPackagesMustBeNullMarked =
        classes()
            .that().resideInAPackage("guru.thomasweber.devagent..")
            .and().haveNameNotMatching(".*(Test|IT|Mother|Fixture|Assert)(\\$.*)?$")
            .and().resideOutsideOfPackage("..testutil..")
            .and().doNotHaveSimpleName("package-info")
            .should(new ArchCondition<>("belong to a @NullMarked package") {
                @Override
                public void check(JavaClass javaClass, ConditionEvents events) {
                    if (!javaClass.getPackage().isAnnotatedWith(NullMarked.class)) {
                        events.add(SimpleConditionEvent.violated(
                            javaClass,
                            String.format(
                                "Production class %s resides in package %s without @NullMarked package-info.java",
                                javaClass.getName(),
                                javaClass.getPackageName()
                            )
                        ));
                    }
                }
            })
            .as("Every production package must declare @NullMarked in package-info.java");

    @ArchTest
    public static final ArchRule methodsAndConstructorsMustNotAcceptOptionalParameters =
        codeUnits()
            .that().areDeclaredInClassesThat().resideInAPackage("guru.thomasweber.devagent..")
            .and().areDeclaredInClassesThat().haveNameNotMatching(".*(Test|IT|Mother|Fixture|Assert)(\\$.*)?$")
            .and().areDeclaredInClassesThat().resideOutsideOfPackage("..testutil..")
            .should(new ArchCondition<>("not declare java.util.Optional parameters") {
                @Override
                public void check(JavaCodeUnit codeUnit, ConditionEvents events) {
                    boolean hasOptionalParam = codeUnit.getRawParameterTypes().stream()
                        .anyMatch(paramType -> paramType.isEquivalentTo(Optional.class));
                    if (hasOptionalParam) {
                        events.add(SimpleConditionEvent.violated(
                            codeUnit,
                            String.format(
                                "Code unit %s declares an Optional parameter; resolve Optional at the calling site instead",
                                codeUnit.getFullName()
                            )
                        ));
                    }
                }
            })
            .as("Production methods and constructors must never accept Optional<T> as a parameter");

    @ArchTest
    public static final ArchRule nonPrivateMethodsMustNotReturnNullable =
        methods()
            .that().areDeclaredInClassesThat().resideInAPackage("guru.thomasweber.devagent..")
            .and().areDeclaredInClassesThat().haveNameNotMatching(".*(Test|IT|Mother|Fixture|Assert)(\\$.*)?$")
            .and().areDeclaredInClassesThat().resideOutsideOfPackage("..testutil..")
            .and().areNotPrivate()
            .should(new ArchCondition<>("not declare @Nullable return types") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    if (method.reflect().getAnnotatedReturnType().isAnnotationPresent(Nullable.class)) {
                        events.add(SimpleConditionEvent.violated(
                            method,
                            String.format(
                                "Non-private method %s declares a @Nullable return type; return Optional<T> or a non-null value instead",
                                method.getFullName()
                            )
                        ));
                    }
                }
            })
            .as("Public, protected, and package-private accessors and methods must never return @Nullable");

    @ArchTest
    public static final ArchRule fieldsMustNotBeOfTypeOptional =
        fields()
            .that().areDeclaredInClassesThat().resideInAPackage("guru.thomasweber.devagent..")
            .and().areDeclaredInClassesThat().haveNameNotMatching(".*(Test|IT|Mother|Fixture|Assert)(\\$.*)?$")
            .and().areDeclaredInClassesThat().resideOutsideOfPackage("..testutil..")
            .should(new ArchCondition<>("not be of type java.util.Optional") {
                @Override
                public void check(JavaField field, ConditionEvents events) {
                    if (field.getRawType().isEquivalentTo(Optional.class)) {
                        events.add(SimpleConditionEvent.violated(
                            field,
                            String.format(
                                "Field %s declares type Optional; store an internal @Nullable field and wrap at accessors instead",
                                field.getFullName()
                            )
                        ));
                    }
                }
            })
            .as("Fields must not be of type Optional<T> (@Nullable internally is preferred so null never escapes)");

    @ArchTest
    public static final ArchRule worktreeStateMustUseDomainValueObjects =
        fields()
            .that().areDeclaredInClassesThat().areAssignableTo(WorktreeState.class)
            .and().areNotStatic()
            .should(new ArchCondition<>("not use raw String, long, Long, or BigDecimal primitives") {
                @Override
                public void check(JavaField field, ConditionEvents events) {
                    JavaClass rawType = field.getRawType();
                    if (rawType.isEquivalentTo(String.class)
                        || rawType.isEquivalentTo(long.class)
                        || rawType.isEquivalentTo(Long.class)
                        || rawType.isEquivalentTo(BigDecimal.class)) {
                        events.add(SimpleConditionEvent.violated(
                            field,
                            String.format(
                                "WorktreeState field %s uses raw %s instead of a strongly-typed domain value object",
                                field.getName(),
                                rawType.getSimpleName()
                            )
                        ));
                    }
                }
            })
            .as("WorktreeState must use strongly-typed domain value objects instead of raw primitives/Strings");

    @ArchTest
    public static final ArchRule publicServiceMethodsMustNotExceedFiveParameters =
        methods()
            .that().areDeclaredInClassesThat().resideInAnyPackage(
                "..workspace..", "..cognitive..", "..remote..", "..orchestration.."
            )
            .and().areDeclaredInClassesThat().haveNameNotMatching(".*(Test|IT|Mother|Fixture|Assert)(\\$.*)?$")
            .and().areDeclaredInClassesThat().areNotInterfaces()
            .and().arePublic()
            .should(new ArchCondition<>("declare at most 5 parameters") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    if (method.getRawParameterTypes().size() > 5) {
                        events.add(SimpleConditionEvent.violated(
                            method,
                            String.format(
                                "Public method %s has %d parameters (> 5); group related inputs into a request or value record",
                                method.getFullName(),
                                method.getRawParameterTypes().size()
                            )
                        ));
                    }
                }
            })
            .as("Public service methods must not exceed 5 parameters (group co-occurring arguments into domain/request records)");
}
