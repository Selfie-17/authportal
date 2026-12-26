package com.selva.authportal.exception;

import lombok.Getter;

/** Gmail did not accept a message. The text is safe to show and store. */
@Getter
public class EmailDeliveryException extends RuntimeException {

    /** The message certainly was not sent, and a later attempt may succeed. */
    private final boolean temporary;

    public EmailDeliveryException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public EmailDeliveryException(String message, Throwable cause, boolean temporary) {
        super(message, cause);
        this.temporary = temporary;
    }
}
