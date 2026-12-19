package guru.thomasweber.devagent;

import io.quarkus.picocli.runtime.PicocliRunner;
import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;

import java.util.Locale;

import static java.util.Objects.isNull;

/**
 * Custom Quarkus CLI entrypoint that suppresses eager Agroal/Hibernate/H2 startup on
 * read-only and diagnostic invocations before handing off to {@link PicocliRunner} (ADR-001, ADR-006).
 */
@QuarkusMain
public final class DevAgentMain {

    static final String DATASOURCE_ACTIVE_PROP = "quarkus.datasource.active";
    static final String HIBERNATE_ACTIVE_PROP = "quarkus.hibernate-orm.active";

    DevAgentMain() {
    }

    public static void main(String... args) {
        if (FastPathDetector.isDatabaseFreeCommand(args)) {
            setDefaultIfAbsent(DATASOURCE_ACTIVE_PROP, "false");
            setDefaultIfAbsent(HIBERNATE_ACTIVE_PROP, "false");
        }
        Quarkus.run(PicocliRunner.class, args);
    }

    private static void setDefaultIfAbsent(String key, String value) {
        if (isNull(System.getProperty(key)) && isNull(System.getenv(toEnvKey(key)))) {
            System.setProperty(key, value);
        }
    }

    static String toEnvKey(String propertyKey) {
        return propertyKey.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }
}
