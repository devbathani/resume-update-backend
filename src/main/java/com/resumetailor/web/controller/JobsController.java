package com.resumetailor.web.controller;

import com.resumetailor.integration.FileStorage;
import com.resumetailor.service.JobService;
import com.resumetailor.service.ResumeService;
import com.resumetailor.service.RunService;
import com.resumetailor.service.UploadService;
import com.resumetailor.web.auth.Principal;
import com.resumetailor.web.dto.ApiResponse;
import com.resumetailor.web.dto.RunView;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Uploads, jobs, answers, resume versions, PDF and runs. */
@RestController
@RequestMapping("/api")
public class JobsController {

    public record UploadRequest(String purpose, String contentType, long size) {
    }

    private final JobService jobs;
    private final ResumeService resumes;
    private final UploadService uploads;
    private final RunService runs;

    public JobsController(JobService jobs, ResumeService resumes, UploadService uploads, RunService runs) {
        this.jobs = jobs;
        this.resumes = resumes;
        this.uploads = uploads;
        this.runs = runs;
    }

    @PostMapping("/uploads")
    public ApiResponse<FileStorage.Upload> upload(@RequestBody UploadRequest in) {
        return ApiResponse.ok(uploads.start(Principal.currentUserId(), in.purpose(), in.contentType(), in.size()));
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<JobService.JobView> create(@RequestBody JobService.CreateJob in) {
        return ApiResponse.ok(jobs.create(Principal.currentUserId(), in));
    }

    @GetMapping("/jobs")
    public ApiResponse<List<JobService.JobSummary>> list() {
        return ApiResponse.ok(jobs.list(Principal.currentUserId()));
    }

    @GetMapping("/jobs/{jobId}")
    public ApiResponse<JobService.JobView> get(@PathVariable String jobId) {
        return ApiResponse.ok(jobs.get(Principal.currentUserId(), jobId));
    }

    @PatchMapping("/jobs/{jobId}")
    public ApiResponse<JobService.JobView> patch(@PathVariable String jobId, @RequestBody JobService.PatchJob in) {
        return ApiResponse.ok(jobs.patch(Principal.currentUserId(), jobId, in));
    }

    @DeleteMapping("/jobs/{jobId}")
    public ApiResponse<Void> delete(@PathVariable String jobId) {
        jobs.delete(Principal.currentUserId(), jobId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/jobs/{jobId}/analyze")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<RunView> analyze(@PathVariable String jobId, @RequestParam(defaultValue = "false") boolean force) {
        return ApiResponse.ok(RunView.of(jobs.analyze(Principal.currentUserId(), jobId, force)));
    }

    @PostMapping("/jobs/{jobId}/answers")
    public ApiResponse<JobService.JobView> answers(@PathVariable String jobId, @RequestBody JobService.Answers in) {
        return ApiResponse.ok(jobs.answer(Principal.currentUserId(), jobId, in));
    }

    @PostMapping("/jobs/{jobId}/resumes")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<RunView> generate(@PathVariable String jobId) {
        return ApiResponse.ok(RunView.of(resumes.start(Principal.currentUserId(), jobId)));
    }

    @GetMapping("/jobs/{jobId}/resumes")
    public ApiResponse<List<ResumeService.VersionSummary>> versions(@PathVariable String jobId) {
        return ApiResponse.ok(resumes.list(Principal.currentUserId(), jobId));
    }

    @GetMapping("/jobs/{jobId}/resumes/{versionId}")
    public ApiResponse<ResumeService.ResumeView> version(@PathVariable String jobId, @PathVariable String versionId) {
        return ApiResponse.ok(resumes.get(Principal.currentUserId(), jobId, versionId));
    }

    @PatchMapping("/jobs/{jobId}/resumes/{versionId}")
    public ApiResponse<ResumeService.ResumeView> edit(@PathVariable String jobId, @PathVariable String versionId,
                                                      @RequestBody ResumeService.PatchResume in) {
        return ApiResponse.ok(resumes.patch(Principal.currentUserId(), jobId, versionId, in));
    }

    @GetMapping("/jobs/{jobId}/resumes/{versionId}/preview")
    public ApiResponse<ResumeService.Preview> preview(@PathVariable String jobId, @PathVariable String versionId) {
        return ApiResponse.ok(resumes.preview(Principal.currentUserId(), jobId, versionId));
    }

    @PostMapping("/jobs/{jobId}/resumes/{versionId}/pdf")
    public ApiResponse<ResumeService.PdfResult> export(@PathVariable String jobId, @PathVariable String versionId) {
        return ApiResponse.ok(resumes.export(Principal.currentUserId(), jobId, versionId));
    }

    @GetMapping("/jobs/{jobId}/resumes/{versionId}/pdf")
    public ApiResponse<ResumeService.PdfResult> pdf(@PathVariable String jobId, @PathVariable String versionId) {
        return ApiResponse.ok(resumes.pdfLink(Principal.currentUserId(), jobId, versionId));
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<RunView> run(@PathVariable String runId) {
        return ApiResponse.ok(RunView.of(runs.get(Principal.currentUserId(), runId)));
    }
}
