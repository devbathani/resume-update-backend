package com.resumetailor.web.error;

import org.springframework.http.HttpStatus;

/** Stable codes the frontend can switch on. Messages are safe to show to the user. */
public enum ErrorCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "The request is invalid."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "Sign in to continue."),
    TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "Your session expired. Sign in again."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Email or password is not correct."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Your session ended. Sign in again."),
    REFRESH_TOKEN_ROTATED(HttpStatus.UNAUTHORIZED, "Your session was refreshed in another tab."),
    EMAIL_TAKEN(HttpStatus.CONFLICT, "An account with this email already exists. Sign in instead."),
    SIGNUP_CLOSED(HttpStatus.FORBIDDEN, "Sign-up is limited to invited emails."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "Not found."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "This method is not allowed here."),
    CONFLICT(HttpStatus.CONFLICT, "This changed while you were editing. Reload and try again."),
    PROFILE_REQUIRED(HttpStatus.CONFLICT, "Add your name and an email or phone to your profile first."),
    JOB_NOT_ANALYZED(HttpStatus.CONFLICT, "Analyze this job first."),
    NO_CONFIRMED_FACTS(HttpStatus.CONFLICT, "Import your resume first, so there are bullets to tailor."),
    NO_SKILL_GROUPS(HttpStatus.CONFLICT, "Your skill categories aren't saved yet. Import your resume again (My resume, then Import resume), or add them under My resume, then Summary and skills."),
    CHECKS_FAILING(HttpStatus.CONFLICT, "Fix the bullets that fail their checks before downloading."),
    UNSUPPORTED_FILE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Use a PNG, JPEG or WebP screenshot, or a PDF resume."),
    FILE_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "That file is over 5 MB."),
    LINK_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "Use a public https job link."),
    AI_CONFIGURATION_ERROR(HttpStatus.SERVICE_UNAVAILABLE, "The AI is not configured on this server."),
    AI_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "The AI is busy. Try again in a minute."),
    AI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "The AI took too long. Try again."),
    AI_INVALID_OUTPUT(HttpStatus.BAD_GATEWAY, "The AI returned something unusable. Try again."),
    AI_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "The AI service failed. Try again."),
    RUN_STALE(HttpStatus.GATEWAY_TIMEOUT, "This step stopped responding. Try again."),
    CONFIGURATION_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "The server is not configured correctly."),
    SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong. Try again.");

    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
