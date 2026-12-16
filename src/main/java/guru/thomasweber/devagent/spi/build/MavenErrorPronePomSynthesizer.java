package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.ErrorProneSpec;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.TargetDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Synthesizes an ephemeral {@code <targetDir>/errorprone-pom.xml} from a module's {@code pom.xml}
 * using {@code combine.children="append"} so Error Prone runs during {@code test-compile}
 * without mutating tracked repository files.
 */
final class MavenErrorPronePomSynthesizer {

    private static final String ERRORPRONE_POM_FILENAME = "errorprone-pom.xml";
    private static final String COMPILER_PLUGIN_ARTIFACT = "maven-compiler-plugin";
    private static final String COMPILER_PLUGIN_GROUP = "org.apache.maven.plugins";
    private static final String TAG_DIRECTORY = "directory";
    private static final String TAG_ARTIFACT_ID = "artifactId";

    private MavenErrorPronePomSynthesizer() {}

    static Optional<Path> synthesize(Path moduleDir, String targetDir, ErrorProneSpec spec) {
        if (!spec.enabled()) {
            return Optional.empty();
        }
        Path pomFile = moduleDir.resolve(MavenBuildSystem.POM_XML);
        if (!Files.isRegularFile(pomFile, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(pomFile)) {
            return Optional.empty();
        }
        try {
            String effectiveTarget = TargetDir.of(targetDir).value();
            String rawXml = PathGuard.readRegularFileBounded(pomFile, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            Document doc = PomDomDocument.parseXmlSafely(rawXml);
            Element project = doc.getDocumentElement();
            if (isNull(project)) {
                return Optional.empty();
            }

            Optional<Path> targetPathOpt = ensureTargetDirectory(moduleDir, effectiveTarget);
            if (targetPathOpt.isEmpty()) {
                return Optional.empty();
            }
            return writeEphemeralPom(doc, project, moduleDir, targetPathOpt.get(), effectiveTarget, spec);
        } catch (IOException | ParserConfigurationException | SAXException | TransformerException | SecurityException _) {
            return Optional.empty();
        }
    }

    private static Optional<Path> ensureTargetDirectory(Path moduleDir, String effectiveTarget) throws IOException {
        Path targetPath = moduleDir.resolve(effectiveTarget);
        if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(targetPath);
        }
        if (Files.isSymbolicLink(targetPath)) {
            return Optional.empty();
        }
        return Optional.of(targetPath);
    }

    private static Optional<Path> writeEphemeralPom(
        Document doc,
        Element project,
        Path moduleDir,
        Path targetPath,
        String effectiveTarget,
        ErrorProneSpec spec
    ) throws IOException, TransformerException {
        Path ephemeralPom = targetPath.resolve(ERRORPRONE_POM_FILENAME);
        Path ephemeralParent = Objects.requireNonNullElse(ephemeralPom.getParent(), targetPath);
        String relToModule = computeRelativePrefix(ephemeralParent, moduleDir);

        String packaging = PomDomDocument.findDirectChildText(project, "packaging").orElse("jar").trim();
        if ("pom".equalsIgnoreCase(packaging)) {
            if (!synthesizeReactorModules(project, moduleDir, ephemeralParent, effectiveTarget, spec)) {
                return Optional.empty();
            }
            adjustParentRelativePath(doc, project, moduleDir, relToModule);
            Element build = PomDomDocument.ensureDirectChild(doc, project, "build");
            PomDomDocument.setOrUpdateText(doc, build, TAG_DIRECTORY, relToModule + effectiveTarget);
            PathGuard.writeOwnerOnlyAtomically(ephemeralPom, PomDomDocument.serializeXml(doc));
            return Optional.of(ephemeralPom);
        }

        adjustParentRelativePath(doc, project, moduleDir, relToModule);
        configureBuildAndCompilerPlugin(doc, project, effectiveTarget, relToModule, spec);
        PathGuard.writeOwnerOnlyAtomically(ephemeralPom, PomDomDocument.serializeXml(doc));
        return Optional.of(ephemeralPom);
    }

    private static boolean synthesizeReactorModules(
        Element project,
        Path reactorRoot,
        Path ephemeralDir,
        String effectiveTarget,
        ErrorProneSpec spec
    ) {
        Element modulesEl = PomDomDocument.findDirectChild(project, "modules").orElse(null);
        if (isNull(modulesEl)) {
            return false;
        }
        boolean synthesizedAny = false;
        NodeList children = modulesEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element modEl && "module".equals(modEl.getTagName())) {
                Optional<String> safeMod = BackendBuildSystem.normalizeModulePath(reactorRoot, modEl.getTextContent().trim());
                Optional<Path> childEphemeral = safeMod.flatMap(mod -> synthesize(reactorRoot.resolve(mod), effectiveTarget, spec));
                if (childEphemeral.isPresent()) {
                    modEl.setTextContent(ephemeralDir.relativize(childEphemeral.get()).toString().replace('\\', '/'));
                    synthesizedAny = true;
                }
            }
        }
        return synthesizedAny;
    }

    private static String computeRelativePrefix(Path ephemeralDir, Path moduleDir) {
        String raw = ephemeralDir.toAbsolutePath().normalize()
            .relativize(moduleDir.toAbsolutePath().normalize())
            .toString()
            .replace('\\', '/');
        if (raw.isEmpty() || ".".equals(raw)) {
            return "";
        }
        if (!raw.endsWith("/")) {
            return raw + "/";
        }
        return raw;
    }

    private static void adjustParentRelativePath(
        Document doc,
        Element project,
        Path moduleDir,
        String relToModule
    ) {
        Element parent = PomDomDocument.findDirectChild(project, "parent").orElse(null);
        if (isNull(parent)) {
            return;
        }
        Element relativePathEl = PomDomDocument.findDirectChild(parent, "relativePath").orElse(null);
        if (nonNull(relativePathEl)) {
            String rel = relativePathEl.getTextContent().trim();
            if (!rel.isEmpty() && !Path.of(rel).isAbsolute()) {
                relativePathEl.setTextContent(relToModule + rel);
            }
            return;
        }
        Path moduleParent = moduleDir.getParent();
        if (nonNull(moduleParent) && Files.isRegularFile(moduleParent.resolve(MavenBuildSystem.POM_XML), LinkOption.NOFOLLOW_LINKS)) {
            PomDomDocument.appendTextElement(doc, parent, "relativePath", relToModule + "../pom.xml");
        }
    }

    private static void configureBuildAndCompilerPlugin(
        Document doc,
        Element project,
        String targetDir,
        String relToModule,
        ErrorProneSpec spec
    ) {
        Element build = PomDomDocument.ensureDirectChild(doc, project, "build");
        PomDomDocument.setOrUpdateText(doc, build, TAG_DIRECTORY, relToModule + targetDir);
        prefixOrDefaultDirectory(doc, build, "sourceDirectory", relToModule, relToModule + "src/main/java");
        prefixOrDefaultDirectory(doc, build, "testSourceDirectory", relToModule, relToModule + "src/test/java");
        adjustResourceDirectories(doc, build, "resources", "resource", relToModule, relToModule + "src/main/resources");
        adjustResourceDirectories(doc, build, "testResources", "testResource", relToModule, relToModule + "src/test/resources");

        Element plugins = PomDomDocument.ensureDirectChild(doc, build, "plugins");
        Element compilerPlugin = findCompilerPlugin(plugins).orElseGet(() -> createCompilerPlugin(doc, plugins));

        Element config = PomDomDocument.ensureDirectChild(doc, compilerPlugin, "configuration");
        PomDomDocument.setOrUpdateText(doc, config, "fork", "true");

        Element compilerArgs = PomDomDocument.ensureDirectChild(doc, config, "compilerArgs");
        compilerArgs.setAttribute("combine.children", "append");
        for (String arg : spec.compilerArgs()) {
            PomDomDocument.appendTextElement(doc, compilerArgs, "arg", arg);
        }

        Element processorPaths = PomDomDocument.ensureDirectChild(doc, config, "annotationProcessorPaths");
        processorPaths.setAttribute("combine.children", "append");
        Element pathEl = doc.createElement("path");
        PomDomDocument.appendTextElement(doc, pathEl, "groupId", spec.groupId());
        PomDomDocument.appendTextElement(doc, pathEl, TAG_ARTIFACT_ID, spec.artifactId());
        PomDomDocument.appendTextElement(doc, pathEl, "version", spec.version());
        processorPaths.appendChild(pathEl);
    }

    private static Element createCompilerPlugin(Document doc, Element plugins) {
        Element created = doc.createElement("plugin");
        PomDomDocument.appendTextElement(doc, created, "groupId", COMPILER_PLUGIN_GROUP);
        PomDomDocument.appendTextElement(doc, created, TAG_ARTIFACT_ID, COMPILER_PLUGIN_ARTIFACT);
        plugins.appendChild(created);
        return created;
    }

    private static void adjustResourceDirectories(
        Document doc,
        Element build,
        String containerTag,
        String itemTag,
        String relToModule,
        String defaultDir
    ) {
        Element container = PomDomDocument.findDirectChild(build, containerTag).orElse(null);
        if (isNull(container)) {
            container = doc.createElement(containerTag);
            Element item = doc.createElement(itemTag);
            PomDomDocument.appendTextElement(doc, item, TAG_DIRECTORY, defaultDir);
            container.appendChild(item);
            build.appendChild(container);
            return;
        }
        NodeList children = container.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element item && itemTag.equals(item.getTagName())) {
                prefixOrDefaultDirectory(doc, item, TAG_DIRECTORY, relToModule, defaultDir);
            }
        }
    }

    private static void prefixOrDefaultDirectory(
        Document doc,
        Element parent,
        String tagName,
        String relToModule,
        String defaultDir
    ) {
        Element existing = PomDomDocument.findDirectChild(parent, tagName).orElse(null);
        if (isNull(existing)) {
            PomDomDocument.appendTextElement(doc, parent, tagName, defaultDir);
            return;
        }
        String value = existing.getTextContent().trim();
        if (!value.isEmpty() && !value.startsWith("${") && !Path.of(value).isAbsolute()) {
            existing.setTextContent(relToModule + value);
        }
    }

    private static Optional<Element> findCompilerPlugin(Element plugins) {
        NodeList children = plugins.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element plugin && "plugin".equals(plugin.getTagName())) {
                Optional<String> artifactId = PomDomDocument.findDirectChildText(plugin, TAG_ARTIFACT_ID);
                if (artifactId.isPresent() && COMPILER_PLUGIN_ARTIFACT.equals(artifactId.get().trim())) {
                    return Optional.of(plugin);
                }
            }
        }
        return Optional.empty();
    }
}
