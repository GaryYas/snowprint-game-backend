package com.snowprint.game.common;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * A client-visible error: an RFC 9457 problem detail with a stable machine-readable {@code code}.
 * Spring renders it directly (it is an {@link ErrorResponseException}).
 */
public class ApiException extends ErrorResponseException {

    public ApiException(HttpStatus status, String code, String message) {
        super(status, problem(status, code, message), null);
    }

    /**
     * No stack trace: these are expected outcomes (e.g. 429 on every start over the limit), rendered
     * as response bodies and never logged with a trace, so capturing one would be wasted work.
     */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }

    /**
     * Builds the problem detail body used for all client-visible errors.
     *
     * @param status the HTTP status
     * @param code   the stable machine-readable error code, e.g. {@code DAILY_LIMIT_REACHED}
     * @param detail the human-readable explanation
     * @return the problem detail with {@code code} as an extra property
     */
    public static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }

    /**
     * Creates a 400 Bad Request error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    /**
     * Creates a 404 Not Found error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message);
    }

    /**
     * Creates a 409 Conflict error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    /**
     * Creates a 410 Gone error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException gone(String code, String message) {
        return new ApiException(HttpStatus.GONE, code, message);
    }

    /**
     * Creates a 429 Too Many Requests error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException tooManyRequests(String code, String message) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    /**
     * Creates a 503 Service Unavailable error.
     *
     * @param code    the stable machine-readable error code
     * @param message the human-readable explanation
     * @return the exception to throw
     */
    public static ApiException unavailable(String code, String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
}
