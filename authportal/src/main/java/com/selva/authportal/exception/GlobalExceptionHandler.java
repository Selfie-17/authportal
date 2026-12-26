package com.selva.authportal.exception;

import com.selva.authportal.dto.ErrorResponse;
import com.selva.authportal.util.LogSafe;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Turns every failure into the same JSON shape. Client mistakes are logged in one line without the
 * submitted values; server faults are logged once with the full stack trace.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String TRY_AGAIN = "The service is temporarily unavailable. Please try again in a moment.";

    // --- Requests the caller can correct -------------------------------------------------------

    /** Also covers MethodArgumentNotValidException. */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<ErrorResponse> handleValidationExceptions(BindException ex) {
        Map<String, String> errors = new HashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            // A conversion failure message contains Java types, so it is replaced.
            errors.put(error.getField(), error.isBindingFailure() ? "This value is not valid." : error.getDefaultMessage());
        }
        log.info("request_rejected code=VALIDATION_FAILED fields={}", errors.keySet());
        return ResponseEntity.badRequest().body(ErrorResponse.builder().status(HttpStatus.BAD_REQUEST.value())
                .code("VALIDATION_FAILED").message("Input validation failed.").errors(errors).build());
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class})
    public ResponseEntity<ErrorResponse> handleParameterValidation(Exception ex) {
        return rejected(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Input validation failed.", ex);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                "The request could not be read. Check that it is complete and correctly formatted.", ex);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER",
                "The value '" + ex.getParameterName() + "' is required.", ex);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(MissingServletRequestPartException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER",
                "The file or value '" + ex.getRequestPartName() + "' is required.", ex);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER",
                "The header '" + ex.getHeaderName() + "' is required.", ex);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                "Invalid value for parameter '" + ex.getName() + "'.", ex);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ErrorResponse body = body(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
                "This address does not support " + LogSafe.clean(ex.getMethod()) + " requests.");
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(ex.getHeaders()).body(body);
    }

    @ExceptionHandler({HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class})
    public ResponseEntity<ErrorResponse> handleMediaType(Exception ex) {
        return ex instanceof HttpMediaTypeNotAcceptableException
                ? ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build()
                : rejected(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                        "This type of content is not supported here.", ex);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException ex) {
        return rejected(HttpStatus.CONTENT_TOO_LARGE, "UPLOAD_TOO_LARGE",
                "The upload is too large. Each file can be up to 25 MB.", ex);
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ErrorResponse> handleBrokenUpload(MultipartException ex, HttpServletResponse servletResponse) {
        if (ClientDisconnectDetector.isClientAbort(ex) || isCommitted(servletResponse)) return null;
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "The upload was incomplete. Please try again.", ex);
    }

    @ExceptionHandler(InvalidInstitutionalEmailException.class)
    public ResponseEntity<ErrorResponse> handleInvalidInstitutionalEmail(InvalidInstitutionalEmailException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_INSTITUTIONAL_EMAIL", ex.getMessage(), ex);
    }

    @ExceptionHandler(InvalidSubmissionException.class)
    public ResponseEntity<ErrorResponse> handleInvalidSubmission(InvalidSubmissionException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_SUBMISSION", ex.getMessage(), ex);
    }

    @ExceptionHandler(FileValidationException.class)
    public ResponseEntity<ErrorResponse> handleFileValidation(FileValidationException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_FILE", ex.getMessage(), ex);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgumentException(
            IllegalArgumentException ex,
            HttpServletResponse servletResponse
    ) {
        if (ClientDisconnectDetector.isClientAbort(ex) || isCommitted(servletResponse)) {
            log.info("client_disconnected type={}", ex.getClass().getSimpleName());
            return null;
        }
        return rejected(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", ex.getMessage(), ex);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleResourceNotFound(ResourceNotFoundException ex) {
        return rejected(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", ex.getMessage(), ex);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(NoResourceFoundException ex) {
        return rejected(HttpStatus.NOT_FOUND, "NOT_FOUND", "This address does not exist.", ex);
    }

    // --- Conflicts -----------------------------------------------------------------------------

    @ExceptionHandler(UserAlreadyExistsException.class)
    public ResponseEntity<ErrorResponse> handleUserAlreadyExists(UserAlreadyExistsException ex) {
        return rejected(HttpStatus.CONFLICT, "USER_ALREADY_EXISTS", ex.getMessage(), ex);
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ErrorResponse> handleConflict(ConflictException ex) {
        return rejected(HttpStatus.CONFLICT, "CONFLICT", ex.getMessage(), ex);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleIntegrity(DataIntegrityViolationException ex) {
        log.warn("request_conflict code=DATA_CONFLICT", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body(HttpStatus.CONFLICT, "DATA_CONFLICT",
                "This change conflicts with an existing record. Refresh the page and try again."));
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, PessimisticLockingFailureException.class})
    public ResponseEntity<ErrorResponse> handleConcurrentChange(DataAccessException ex) {
        log.warn("request_conflict code=CONCURRENT_CHANGE", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body(HttpStatus.CONFLICT, "CONCURRENT_CHANGE",
                "Someone else changed this at the same time. Refresh the page and try again."));
    }

    // --- Sign-in and permission ----------------------------------------------------------------

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ErrorResponse> handleInvalidCredentials(InvalidCredentialsException ex) {
        return rejected(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", ex.getMessage(), ex);
    }

    @ExceptionHandler(PasswordConfirmationRequiredException.class)
    public ResponseEntity<ErrorResponse> handleUnconfirmedPassword(PasswordConfirmationRequiredException ex) {
        return rejected(HttpStatus.FORBIDDEN, "PASSWORD_CONFIRMATION_REQUIRED", ex.getMessage(), ex);
    }

    @ExceptionHandler(EmailDeliveryException.class)
    public ResponseEntity<ErrorResponse> handleEmailDelivery(EmailDeliveryException ex) {
        log.warn("email_delivery_failed", ex);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(body(HttpStatus.BAD_GATEWAY, "EMAIL_NOT_SENT", ex.getMessage()));
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ErrorResponse> handleTooManyRequests(TooManyRequestsException ex) {
        log.info("request_rejected status=429 code=TOO_MANY_REQUESTS");
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(body(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", ex.getMessage()));
    }

    @ExceptionHandler({UserDisabledException.class, DisabledException.class})
    public ResponseEntity<ErrorResponse> handleUserDisabled(Exception ex) {
        return rejected(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", ex.getMessage(), ex);
    }

    @ExceptionHandler(OAuthAuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleOAuthAuthenticationException(OAuthAuthenticationException ex) {
        return rejected(HttpStatus.BAD_REQUEST, "OAUTH_ERROR", ex.getMessage(), ex);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleAuthenticationException(Exception ex) {
        return rejected(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                "Authentication failed. Please verify your credentials.", ex);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDeniedException(AccessDeniedException ex) {
        log.warn("access result=denied");
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body(HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                "You do not have permission to access this resource."));
    }

    // --- Server faults -------------------------------------------------------------------------

    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class,
            TransientDataAccessException.class})
    public ResponseEntity<ErrorResponse> handleDatabaseUnavailable(Exception ex) {
        log.error("database result=unavailable", ex);
        return unavailable("SERVICE_UNAVAILABLE", TRY_AGAIN);
    }

    @ExceptionHandler(StorageUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleStorageUnavailable(StorageUnavailableException ex,
                                                                  HttpServletResponse servletResponse) {
        log.error("storage result=unavailable committed={}", isCommitted(servletResponse), ex);
        // Passing the fault on makes the server cut the connection, so a half-sent file is not taken for a whole one.
        if (isCommitted(servletResponse)) throw ex;
        return unavailable("STORAGE_UNAVAILABLE", "File storage is temporarily unavailable. Please try again in a moment.");
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<ErrorResponse> handleAsyncTimeout(AsyncRequestTimeoutException ex,
                                                            HttpServletResponse servletResponse) {
        log.error("request result=timed_out");
        return isCommitted(servletResponse) ? null : unavailable("REQUEST_TIMEOUT", TRY_AGAIN);
    }

    /**
     * Client/proxy aborted the connection (timeout, navigation, or closed socket).
     * Do not attempt a JSON error body — Jackson would write to a dead stream and
     * can raise "Self-suppression not permitted" when the same failure is added as suppressed.
     */
    @ExceptionHandler({AsyncRequestNotUsableException.class, HttpMessageNotWritableException.class})
    public void handleUnusableResponse(Exception ex) {
        if (ClientDisconnectDetector.isClientAbort(ex)) {
            log.info("client_disconnected type={}", ex.getClass().getSimpleName());
        } else {
            log.error("response_not_written", ex);
        }
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<ErrorResponse> handleIoException(IOException ex, HttpServletResponse servletResponse) throws Exception {
        return handleGeneralException(ex, servletResponse);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneralException(Exception ex, HttpServletResponse servletResponse) throws Exception {
        if (ClientDisconnectDetector.isClientAbort(ex)) {
            log.info("client_disconnected type={}", ex.getClass().getSimpleName());
            return null;
        }
        if (isCommitted(servletResponse)) {
            log.error("request result=failed_after_response_started", ex);
            throw ex;
        }
        if (ex instanceof org.springframework.web.ErrorResponse known && !known.getStatusCode().is5xxServerError()) {
            return rejected(known.getStatusCode(), "REQUEST_REJECTED", "The request could not be processed.", ex);
        }
        log.error("request result=failed", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body(HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_SERVER_ERROR", "An unexpected error occurred. Please try again later."));
    }

    private static ResponseEntity<ErrorResponse> rejected(HttpStatusCode status, String code, String message, Exception ex) {
        log.info("request_rejected status={} code={} type={}", status.value(), code, ex.getClass().getSimpleName());
        return ResponseEntity.status(status).body(body(status, code, message));
    }

    private static ResponseEntity<ErrorResponse> unavailable(String code, String message) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "10")
                .body(body(HttpStatus.SERVICE_UNAVAILABLE, code, message));
    }

    private static ErrorResponse body(HttpStatusCode status, String code, String message) {
        return ErrorResponse.builder().status(status.value()).code(code).message(message).build();
    }

    private static boolean isCommitted(HttpServletResponse servletResponse) {
        return servletResponse != null && servletResponse.isCommitted();
    }
}
