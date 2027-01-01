package org.artifactory.dapr;

/** A Dapr sidecar call failed: the sidecar was unreachable or answered with an error. */
public class DaprException extends RuntimeException {

    private final int status;
    private final String errorCode;

    public DaprException(String message, Throwable cause) {
        super(message, cause);
        this.status = -1;
        this.errorCode = null;
    }

    public DaprException(String message, int status, String errorCode) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    /** HTTP status the sidecar answered with, or -1 when there was no answer. */
    public int getStatus() {
        return status;
    }

    /** Dapr's {@code errorCode} (for example {@code ERR_STATE_SAVE}), or null when the sidecar sent none. */
    public String getErrorCode() {
        return errorCode;
    }
}
