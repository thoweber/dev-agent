package guru.thomasweber.devagent;

import java.util.Set;

import static java.util.Objects.isNull;

/**
 * Classifies CLI invocations before Quarkus runtime bootstrap so read-only and diagnostic
 * subcommands skip eager Agroal/Hibernate/H2 initialization and satisfy the &lt;50 ms cold-start SLA
 * (ADR-001, ADR-006).
 */
public final class FastPathDetector {

    private static final Set<String> ALWAYS_DB_FREE_COMMANDS = Set.of(
        "status",
        "logs",
        "metrics",
        "init"
    );

    private static final Set<String> VALUE_OPTIONS = Set.of(
        "-d",
        "--dir",
        "--workspace"
    );

    private FastPathDetector() {
    }

    public static boolean isDatabaseFreeCommand(String... args) {
        if (args.length == 0) {
            return true;
        }
        String subcommand = null;
        boolean hasFix = false;
        boolean skipNext = false;

        for (String arg : args) {
            if (skipNext) {
                skipNext = false;
                continue;
            }
            if (VALUE_OPTIONS.contains(arg)) {
                skipNext = true;
                continue;
            }
            if (isHelpOrVersionFlag(arg)) {
                return true;
            }
            if ("--fix".equals(arg)) {
                hasFix = true;
                continue;
            }
            if (arg.startsWith("-")) {
                continue;
            }
            if (isNull(subcommand)) {
                subcommand = arg;
            }
        }

        if (isNull(subcommand)) {
            return true;
        }
        if (ALWAYS_DB_FREE_COMMANDS.contains(subcommand)) {
            return true;
        }
        return "doctor".equals(subcommand) && !hasFix;
    }

    private static boolean isHelpOrVersionFlag(String arg) {
        return "--help".equals(arg)
            || "-h".equals(arg)
            || "--version".equals(arg)
            || "-V".equals(arg);
    }
}
