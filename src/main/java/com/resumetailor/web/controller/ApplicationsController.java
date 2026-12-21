package com.resumetailor.web.controller;

import com.resumetailor.domain.model.Application;
import com.resumetailor.service.ApplicationService;
import com.resumetailor.web.auth.Principal;
import com.resumetailor.web.dto.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/applications")
public class ApplicationsController {

    private final ApplicationService applications;

    public ApplicationsController(ApplicationService applications) {
        this.applications = applications;
    }

    @GetMapping
    public ApiResponse<List<Application>> list() {
        return ApiResponse.ok(applications.list(Principal.currentUserId()));
    }

    @GetMapping("/summary")
    public ApiResponse<ApplicationService.Summary> summary() {
        return ApiResponse.ok(applications.summary(Principal.currentUserId()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Application> create(@RequestBody ApplicationService.Input in) {
        return ApiResponse.ok(applications.create(Principal.currentUserId(), in));
    }

    @PatchMapping("/{applicationId}")
    public ApiResponse<Application> update(@PathVariable String applicationId, @RequestBody ApplicationService.Input in) {
        return ApiResponse.ok(applications.update(Principal.currentUserId(), applicationId, in));
    }

    @DeleteMapping("/{applicationId}")
    public ApiResponse<Void> delete(@PathVariable String applicationId) {
        applications.delete(Principal.currentUserId(), applicationId);
        return ApiResponse.ok(null);
    }
}
