package org.artifactory.dapr.binstore;

/** {@link DaprBlobStore} could not complete an operation; the message names the component that failed. */
public class DaprBlobStoreException extends RuntimeException {

    public DaprBlobStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
