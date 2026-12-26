package com.selva.authportal.exception;

/** The record changed or already exists, so the request cannot be applied as sent. */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
