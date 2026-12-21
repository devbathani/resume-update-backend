package com.resumetailor.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.resumetailor.web.error.ErrorCode;

/** Response envelope shared by every route (same shape as govyrl-backend). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(boolean success, T data, String error, String message) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null, null);
    }

    public static <T> ApiResponse<T> failure(ErrorCode code, String message) {
        return new ApiResponse<>(false, null, code.name(), message);
    }
}
