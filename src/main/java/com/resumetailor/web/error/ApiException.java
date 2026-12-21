package com.resumetailor.web.error;

/**
 * An error with a stable code. {@code detail} is for logs only; the client always gets
 * the code's user-facing message unless {@link #publicMessage} is set.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final String publicMessage;

    public ApiException(ErrorCode code) {
        this(code, null, null);
    }

    public ApiException(ErrorCode code, String detail) {
        this(code, detail, null);
    }

    public ApiException(ErrorCode code, String detail, String publicMessage) {
        super(detail == null ? code.name() : detail);
        this.code = code;
        this.publicMessage = publicMessage;
    }

    public ErrorCode code() {
        return code;
    }

    public String publicMessage() {
        return publicMessage != null ? publicMessage : code.defaultMessage();
    }
}
