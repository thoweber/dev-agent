# Rule: REST API & DTO Invariants
* All endpoint inputs must have Jakarta Validation annotations (@NotNull, @Valid, @Size).
* Return Response.created() or Response.ok() with explicit entity DTOs.
