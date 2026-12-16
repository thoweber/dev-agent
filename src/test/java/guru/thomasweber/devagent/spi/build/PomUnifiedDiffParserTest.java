package guru.thomasweber.devagent.spi.build;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PomUnifiedDiffParserTest {

    @Test
    @DisplayName("Given unified diff touching root and module pom.xml - when collectPomDiffChunks - then collects added lines and line numbers")
    void givenUnifiedDiff_whenCollectPomDiffChunks_thenCollectsAddedLinesAndLineNumbers() {
        String diff = """
            diff --git a/pom.xml b/pom.xml
            index 111..222 100644
            --- a/pom.xml
            +++ b/pom.xml
            @@ -10,1 +10,2 @@
             <dependencies>
            +  <version>1.2.3</version>
            diff --git a/src/Foo.java b/src/Foo.java
            --- a/src/Foo.java
            +++ b/src/Foo.java
            @@ -1,0 +1,1 @@
            +class Foo {}
            diff --git a/../escape/pom.xml b/../escape/pom.xml
            --- a/../escape/pom.xml
            +++ b/../escape/pom.xml
            @@ -1,0 +1,1 @@
            +<bad/>
            """;

        Map<String, PomUnifiedDiffParser.PomDiffChunk> chunks = PomUnifiedDiffParser.collectPomDiffChunks(diff);

        assertThat(chunks).containsOnlyKeys("pom.xml");
        assertThat(chunks.get("pom.xml").addedLines().toString()).contains("<version>1.2.3</version>");
        assertThat(chunks.get("pom.xml").changedNewLines()).containsExactly(11);
    }
}
