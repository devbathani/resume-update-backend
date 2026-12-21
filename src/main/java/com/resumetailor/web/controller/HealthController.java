package com.resumetailor.web.controller;

import com.resumetailor.config.AppProperties;
import com.resumetailor.web.dto.ApiResponse;
import com.resumetailor.web.dto.HealthResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private final String stage;

    public HealthController(AppProperties props) {
        this.stage = props.stage();
    }

    @GetMapping("/api/health")
    public ApiResponse<HealthResponse> health() {
        return ApiResponse.ok(new HealthResponse("resume-tailor", "ok", stage));
    }
}
