package guru.thomasweber.devagent.spi.build;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PomDomDocumentTest {

    @Test
    @DisplayName("Given valid XML - when parseXmlSafely, update direct child, and serializeXml - then preserves structure")
    void givenValidXml_whenParseUpdateSerialize_thenPreservesStructure() throws Exception {
        Document doc = PomDomDocument.parseXmlSafely("<project><artifactId>demo</artifactId></project>");
        Element root = doc.getDocumentElement();

        assertThat(PomDomDocument.findDirectChildText(root, "artifactId")).contains("demo");
        assertThat(PomDomDocument.findDirectChild(root, "missing")).isEmpty();

        Element props = PomDomDocument.ensureDirectChild(doc, root, "properties");
        assertThat(PomDomDocument.ensureDirectChild(doc, root, "properties")).isSameAs(props);

        PomDomDocument.setOrUpdateText(doc, props, "java.version", "21");
        PomDomDocument.setOrUpdateText(doc, props, "java.version", "25");

        String serialized = PomDomDocument.serializeXml(doc);
        assertThat(serialized).contains("<java.version>25</java.version>");
    }

    @Test
    @DisplayName("Given XML with DOCTYPE - when parseXmlSafely - then rejects XXE")
    void givenDoctypeXml_whenParseXmlSafely_thenThrowsSaxException() {
        String xxe = "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><project/>";
        assertThatThrownBy(() -> PomDomDocument.parseXmlSafely(xxe))
            .isInstanceOf(SAXParseException.class);
    }
}
