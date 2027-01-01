package org.artifactory.dapr;

/** A conditional state write lost: the etag no longer matches, or an insert found the key already present. */
public class DaprEtagMismatchException extends DaprException {

    public DaprEtagMismatchException(String message, String errorCode) {
        super(message, 409, errorCode);
    }
}
