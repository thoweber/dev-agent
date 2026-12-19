package guru.thomasweber.devagent;

import java.util.Set;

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
        String subcommand = "";
        boolean hasFix = false;
        boolean skipNext = false;

        for (String arg : args) {
            if (skipNext) {
                skipNext = false;
            } else if (VALUE_OPTIONS.contains(arg)) {
                skipNext = true;
            } else if (isHelpOrVersionFlag(arg)) {
                return true;
            } else if ("--fix".equals(arg)) {
                hasFix = true;
            } else if (isPositionalCandidate(arg, subcommand)) {
                subcommand = arg;
            }
        }
        return isDbFreeSubcommand(subcommand, hasFix);
    }

    private static boolean isPositionalCandidate(String arg, String currentSubcommand) {
        return currentSubcommand.isEmpty() && !arg.startsWith("-");
    }

    private static boolean isDbFreeSubcommand(String subcommand, boolean hasFix) {
        if (subcommand.isEmpty() || ALWAYS_DB_FREE_COMMANDS.contains(subcommand)) {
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
