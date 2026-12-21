package com.resumetailor.web.auth;

import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** The signed-in user of the current request, set by {@link JwtAuthFilter}. */
public record Principal(String userId, String email, String sessionId) {

    public static final String ATTRIBUTE = "resumeTailor.principal";

    public static Principal current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        Object value = attributes == null ? null : attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (value instanceof Principal principal) {
            return principal;
        }
        throw new ApiException(ErrorCode.UNAUTHORIZED, "No principal on request");
    }

    public static String currentUserId() {
        return current().userId();
    }
}
