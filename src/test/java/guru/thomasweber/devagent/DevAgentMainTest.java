package guru.thomasweber.devagent;

import io.quarkus.picocli.runtime.PicocliRunner;
import io.quarkus.runtime.Quarkus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

class DevAgentMainTest {

    @BeforeEach
    @AfterEach
    void clearProperties() {
        System.clearProperty(DevAgentMain.DATASOURCE_ACTIVE_PROP);
        System.clearProperty(DevAgentMain.HIBERNATE_ACTIVE_PROP);
    }

    @Test
    @DisplayName("Given database-free fast-path args - when main runs - then disables datasource and Hibernate before launching PicocliRunner")
    void testFastPathDisablesDatasourceAndHibernate() {
        try (MockedStatic<Quarkus> quarkus = mockStatic(Quarkus.class)) {
            DevAgentMain.main("status", "--json");

            assertThat(System.getProperty(DevAgentMain.DATASOURCE_ACTIVE_PROP)).isEqualTo("false");
            assertThat(System.getProperty(DevAgentMain.HIBERNATE_ACTIVE_PROP)).isEqualTo("false");
            quarkus.verify(() -> Quarkus.run(PicocliRunner.class, new String[] {"status", "--json"}));
        }
    }

    @Test
    @DisplayName("Given stateful command args - when main runs - then leaves datasource and Hibernate properties unset")
    void testStatefulCommandKeepsDatabaseActive() {
        try (MockedStatic<Quarkus> quarkus = mockStatic(Quarkus.class)) {
            DevAgentMain.main("feature", "Add metrics");

            assertThat(System.getProperty(DevAgentMain.DATASOURCE_ACTIVE_PROP)).isNull();
            assertThat(System.getProperty(DevAgentMain.HIBERNATE_ACTIVE_PROP)).isNull();
            quarkus.verify(() -> Quarkus.run(PicocliRunner.class, new String[] {"feature", "Add metrics"}));
        }
    }

    @Test
    @DisplayName("Given explicit system properties already set - when fast-path main runs - then preserves caller overrides")
    void testPreservesExistingSystemProperties() {
        System.setProperty(DevAgentMain.DATASOURCE_ACTIVE_PROP, "true");
        System.setProperty(DevAgentMain.HIBERNATE_ACTIVE_PROP, "true");

        try (MockedStatic<Quarkus> quarkus = mockStatic(Quarkus.class)) {
            DevAgentMain.main("--help");

            assertThat(System.getProperty(DevAgentMain.DATASOURCE_ACTIVE_PROP)).isEqualTo("true");
            assertThat(System.getProperty(DevAgentMain.HIBERNATE_ACTIVE_PROP)).isEqualTo("true");
            quarkus.verify(() -> Quarkus.run(PicocliRunner.class, new String[] {"--help"}));
        }
    }

    @Test
    @DisplayName("Given standalone --version or -V - when main runs - then prints version without booting Quarkus")
    void testStandaloneVersionFastPathSkipsQuarkus() {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (MockedStatic<Quarkus> quarkus = mockStatic(Quarkus.class)) {
            System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            DevAgentMain.main("--version");
            DevAgentMain.main("-V");

            assertThat(buffer.toString(StandardCharsets.UTF_8))
                .isEqualTo(DevAgentMain.VERSION + System.lineSeparator() + DevAgentMain.VERSION + System.lineSeparator());
            quarkus.verifyNoInteractions();
        } finally {
            System.setOut(originalOut);
        }
    }

    @Test
    @DisplayName("Given dotted and hyphenated property keys - when converting to env key - then uppercases and replaces separators")
    void testEnvKeyConversion() {
        assertThat(DevAgentMain.toEnvKey("quarkus.datasource.active")).isEqualTo("QUARKUS_DATASOURCE_ACTIVE");
        assertThat(DevAgentMain.toEnvKey("quarkus.hibernate-orm.active")).isEqualTo("QUARKUS_HIBERNATE_ORM_ACTIVE");
    }
}
