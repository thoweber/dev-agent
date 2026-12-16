package guru.thomasweber.devagent.spi.build;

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
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;

/**
 * XXE-safe DOM XML parsing, serialization, and element-manipulation utilities for Maven POM synthesis.
 */
final class PomDomDocument {

    private PomDomDocument() {}

    static Document parseXmlSafely(String xml) throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    static String serializeXml(Document doc) throws TransformerException {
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

    static Optional<Element> findDirectChild(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el && tagName.equals(el.getTagName())) {
                return Optional.of(el);
            }
        }
        return Optional.empty();
    }

    static Optional<String> findDirectChildText(Element parent, String tagName) {
        return findDirectChild(parent, tagName)
            .map(child -> Objects.requireNonNullElse(child.getTextContent(), ""));
    }

    static Element ensureDirectChild(Document doc, Element parent, String tagName) {
        Optional<Element> existing = findDirectChild(parent, tagName);
        if (existing.isPresent()) {
            return existing.get();
        }
        Element created = doc.createElement(tagName);
        parent.appendChild(created);
        return created;
    }

    static void appendTextElement(Document doc, Element parent, String tagName, String text) {
        Element el = doc.createElement(tagName);
        el.setTextContent(text);
        parent.appendChild(el);
    }

    static void setOrUpdateText(Document doc, Element parent, String tagName, String value) {
        Element existing = findDirectChild(parent, tagName).orElse(null);
        if (isNull(existing)) {
            appendTextElement(doc, parent, tagName, value);
        } else {
            existing.setTextContent(value);
        }
    }
}
