package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.CiCheckRun;

/**
 * Object Mother factory providing canonical {@link CiCheckRun} domain fixtures.
 */
public final class CiCheckRunMother {

    private CiCheckRunMother() {}

    public static CiCheckRun.CiCheckRunBuilder builder(long id, String name) {
        return CiCheckRun.builder()
            .id(id)
            .name(name)
            .status("completed")
            .conclusion("success")
            .detailsUrl("https://github.com/thoweber/dev-agent/runs/" + id);
    }

    public static CiCheckRun passed(long id, String name) {
        return builder(id, name).status("completed").conclusion("success").build();
    }

    public static CiCheckRun failed(long id, String name, String conclusion) {
        return builder(id, name).status("completed").conclusion(conclusion).build();
    }

    public static CiCheckRun inProgress(long id, String name) {
        return builder(id, name).status("in_progress").conclusion(null).build();
    }
}
