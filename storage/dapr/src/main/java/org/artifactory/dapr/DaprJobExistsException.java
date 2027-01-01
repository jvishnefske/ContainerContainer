package org.artifactory.dapr;

/** {@link DaprClient#scheduleJob} without overwrite found a job of the same name (HTTP 409, AlreadyExists). */
public class DaprJobExistsException extends DaprException {

    public DaprJobExistsException(String message, String errorCode) {
        super(message, 409, errorCode);
    }
}
