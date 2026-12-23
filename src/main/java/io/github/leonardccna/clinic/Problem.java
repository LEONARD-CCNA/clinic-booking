package io.github.leonardccna.clinic;

import org.springframework.http.HttpStatus;

/** Something the caller asked for that can't be done, with a message meant for them. */
public final class Problem extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;

    private Problem(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static Problem notFound(String message) {
        return new Problem(HttpStatus.NOT_FOUND, message);
    }

    /** The request makes no sense, whenever it's sent. */
    static Problem invalid(String message) {
        return new Problem(HttpStatus.BAD_REQUEST, message);
    }

    /** The request makes sense, but not as things stand now. */
    static Problem conflict(String message) {
        return new Problem(HttpStatus.CONFLICT, message);
    }
}
