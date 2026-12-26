package com.selva.authportal.exception;

/** File storage did not answer or refused the operation. This is a server fault, never a client disconnect. */
public class StorageUnavailableException extends RuntimeException {

    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
