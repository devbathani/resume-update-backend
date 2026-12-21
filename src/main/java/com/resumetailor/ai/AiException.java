package com.resumetailor.ai;

import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;

/** An AI step failure with one of the AI_* codes (TECHNICAL_PLAN.md §2.3). */
public class AiException extends ApiException {

    public AiException(ErrorCode code, String detail) {
        super(code, detail);
    }
}
