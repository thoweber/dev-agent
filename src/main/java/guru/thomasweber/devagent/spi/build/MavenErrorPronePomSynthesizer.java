package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.ErrorProneSpec;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.TargetDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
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

    private MavenErrorPronePomSynthesizer() {
    }

    static Optional<Path> synthesize(Path moduleDir, String targetDir, ErrorProneSpec spec) {
        if (isNull(moduleDir) || isNull(spec) || !spec.enabled()) {
            return Optional.empty();
        }
        Path pomFile = moduleDir.resolve(MavenBuildSystem.POM_XML);
        if (!Files.isRegularFile(pomFile, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(pomFile)) {
            return Optional.empty();
        }
        try {
            String effectiveTarget = TargetDir.of(targetDir).value();
            String rawXml = PathGuard.readRegularFileBounded(pomFile, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            Document doc = parseXmlSafely(rawXml);
            Element project = doc.getDocumentElement();
            if (isNull(project)) {
                return Optional.empty();
            }

            Path targetPath = moduleDir.resolve(effectiveTarget);
            if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(targetPath);
            }
            if (Files.isSymbolicLink(targetPath)) {
                return Optional.empty();
            }
            Path ephemeralPom = targetPath.resolve(ERRORPRONE_POM_FILENAME);
            Path ephemeralParent = Objects.requireNonNullElse(ephemeralPom.getParent(), targetPath);
            String relToModule = computeRelativePrefix(ephemeralParent, moduleDir);

            String packaging = findDirectChildText(project, "packaging").orElse("jar").trim();
            if ("pom".equalsIgnoreCase(packaging)) {
                if (!synthesizeReactorModules(project, moduleDir, ephemeralParent, effectiveTarget, spec)) {
                    return Optional.empty();
                }
                adjustParentRelativePath(doc, project, moduleDir, relToModule);
                Element build = ensureDirectChild(doc, project, "build");
                setOrUpdateDirectory(doc, build, TAG_DIRECTORY, relToModule + effectiveTarget);
                PathGuard.writeOwnerOnlyAtomically(ephemeralPom, serializeXml(doc));
                return Optional.of(ephemeralPom);
            }

            adjustParentRelativePath(doc, project, moduleDir, relToModule);
            configureBuildAndCompilerPlugin(doc, project, effectiveTarget, relToModule, spec);
            PathGuard.writeOwnerOnlyAtomically(ephemeralPom, serializeXml(doc));
            return Optional.of(ephemeralPom);
        } catch (IOException | ParserConfigurationException | SAXException | TransformerException | SecurityException _) {
            return Optional.empty();
        }
    }

    private static boolean synthesizeReactorModules(
        Element project,
        Path reactorRoot,
        Path ephemeralDir,
        String effectiveTarget,
        ErrorProneSpec spec
    ) {
        Element modulesEl = findDirectChild(project, "modules").orElse(null);
        if (isNull(modulesEl)) {
            return false;
        }
        boolean synthesizedAny = false;
        NodeList children = modulesEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element modEl && "module".equals(modEl.getTagName())) {
                String modRaw = modEl.getTextContent().trim();
                Optional<String> safeMod = BackendBuildSystem.normalizeModulePath(reactorRoot, modRaw);
                if (safeMod.isEmpty()) {
                    continue;
                }
                Path modDir = reactorRoot.resolve(safeMod.get());
                Optional<Path> childEphemeral = synthesize(modDir, effectiveTarget, spec);
                if (childEphemeral.isPresent()) {
                    String relModulePom = ephemeralDir.relativize(childEphemeral.get()).toString().replace('\\', '/');
                    modEl.setTextContent(relModulePom);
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
        Element parent = findDirectChild(project, "parent").orElse(null);
        if (isNull(parent)) {
            return;
        }
        Element relativePathEl = findDirectChild(parent, "relativePath").orElse(null);
        if (nonNull(relativePathEl)) {
            String rel = relativePathEl.getTextContent().trim();
            if (!rel.isEmpty() && !Path.of(rel).isAbsolute()) {
                relativePathEl.setTextContent(relToModule + rel);
            }
            return;
        }
        Path moduleParent = moduleDir.getParent();
        if (nonNull(moduleParent)) {
            Path parentPom = moduleParent.resolve(MavenBuildSystem.POM_XML);
            if (Files.isRegularFile(parentPom, LinkOption.NOFOLLOW_LINKS)) {
                appendTextElement(doc, parent, "relativePath", relToModule + "../pom.xml");
            }
        }
    }

    private static void configureBuildAndCompilerPlugin(
        Document doc,
        Element project,
        String targetDir,
        String relToModule,
        ErrorProneSpec spec
    ) {
        Element build = ensureDirectChild(doc, project, "build");
        setOrUpdateDirectory(doc, build, TAG_DIRECTORY, relToModule + targetDir);
        prefixOrDefaultDirectory(doc, build, "sourceDirectory", relToModule, relToModule + "src/main/java");
        prefixOrDefaultDirectory(doc, build, "testSourceDirectory", relToModule, relToModule + "src/test/java");
        adjustResourceDirectories(doc, build, "resources", "resource", relToModule, relToModule + "src/main/resources");
        adjustResourceDirectories(doc, build, "testResources", "testResource", relToModule, relToModule + "src/test/resources");

        Element plugins = ensureDirectChild(doc, build, "plugins");
        Element compilerPlugin = findCompilerPlugin(plugins).orElseGet(() -> {
            Element created = doc.createElement("plugin");
            appendTextElement(doc, created, "groupId", COMPILER_PLUGIN_GROUP);
            appendTextElement(doc, created, TAG_ARTIFACT_ID, COMPILER_PLUGIN_ARTIFACT);
            plugins.appendChild(created);
            return created;
        });

        Element config = ensureDirectChild(doc, compilerPlugin, "configuration");
        setOrUpdateDirectory(doc, config, "fork", "true");

        Element compilerArgs = ensureDirectChild(doc, config, "compilerArgs");
        compilerArgs.setAttribute("combine.children", "append");
        for (String arg : spec.compilerArgs()) {
            appendTextElement(doc, compilerArgs, "arg", arg);
        }

        Element processorPaths = ensureDirectChild(doc, config, "annotationProcessorPaths");
        processorPaths.setAttribute("combine.children", "append");
        Element pathEl = doc.createElement("path");
        appendTextElement(doc, pathEl, "groupId", spec.groupId());
        appendTextElement(doc, pathEl, TAG_ARTIFACT_ID, spec.artifactId());
        appendTextElement(doc, pathEl, "version", spec.version());
        processorPaths.appendChild(pathEl);
    }

    private static void adjustResourceDirectories(
        Document doc,
        Element build,
        String containerTag,
        String itemTag,
        String relToModule,
        String defaultDir
    ) {
        Element container = findDirectChild(build, containerTag).orElse(null);
        if (isNull(container)) {
            container = doc.createElement(containerTag);
            Element item = doc.createElement(itemTag);
            appendTextElement(doc, item, TAG_DIRECTORY, defaultDir);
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
        Element existing = findDirectChild(parent, tagName).orElse(null);
        if (isNull(existing)) {
            appendTextElement(doc, parent, tagName, defaultDir);
            return;
        }
        String value = existing.getTextContent().trim();
        if (!value.isEmpty() && !value.startsWith("${") && !Path.of(value).isAbsolute()) {
            existing.setTextContent(relToModule + value);
        }
    }

    private static void setOrUpdateDirectory(Document doc, Element parent, String tagName, String value) {
        Element existing = findDirectChild(parent, tagName).orElse(null);
        if (isNull(existing)) {
            appendTextElement(doc, parent, tagName, value);
        } else {
            existing.setTextContent(value);
        }
    }

    private static Optional<Element> findCompilerPlugin(Element plugins) {
        NodeList children = plugins.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element plugin && "plugin".equals(plugin.getTagName())) {
                Optional<String> artifactId = findDirectChildText(plugin, TAG_ARTIFACT_ID);
                if (artifactId.isPresent() && COMPILER_PLUGIN_ARTIFACT.equals(artifactId.get().trim())) {
                    return Optional.of(plugin);
                }
            }
        }
        return Optional.empty();
    }

    private static Element ensureDirectChild(Document doc, Element parent, String tagName) {
        Optional<Element> existing = findDirectChild(parent, tagName);
        if (existing.isPresent()) {
            return existing.get();
        }
        Element created = doc.createElement(tagName);
        parent.appendChild(created);
        return created;
    }

    private static Optional<Element> findDirectChild(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el && tagName.equals(el.getTagName())) {
                return Optional.of(el);
            }
        }
        return Optional.empty();
    }

    private static Optional<String> findDirectChildText(Element parent, String tagName) {
        return findDirectChild(parent, tagName)
            .map(child -> Objects.requireNonNullElse(child.getTextContent(), ""));
    }

    private static void appendTextElement(Document doc, Element parent, String tagName, String text) {
        Element el = doc.createElement(tagName);
        el.setTextContent(text);
        parent.appendChild(el);
    }

    private static Document parseXmlSafely(String xml) throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private static String serializeXml(Document doc) throws TransformerException {
        TransformerFactory transformerFactory = TransformerFactory.newInstance();
        transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        Transformer transformer = transformerFactory.newTransformer();
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        StringWriter writer = new StringWriter();
        transformer.transform(new DOMSource(doc), new StreamResult(writer));
        return writer.toString();
    }
}
