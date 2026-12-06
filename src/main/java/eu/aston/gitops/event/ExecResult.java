package eu.aston.gitops.event;

public enum ExecResult {
    /** no task is registered under this name */
    UNKNOWN,
    /** a run was queued for immediate execution */
    STARTED,
    /** a run is already in progress, another one will start right after it finishes */
    PENDING;

    public boolean accepted() {
        return this != UNKNOWN;
    }
}
