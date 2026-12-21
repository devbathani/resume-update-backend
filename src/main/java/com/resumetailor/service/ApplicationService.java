package com.resumetailor.service;

import com.resumetailor.domain.model.Application;
import com.resumetailor.domain.model.Job;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The application log (TECHNICAL_PLAN.md §4, stage 6). Summary is counts only, no score. */
@Service
public class ApplicationService {

    public static final Set<String> OUTCOMES = Set.of("no_reply", "rejected", "call", "interview", "offer");
    private static final Set<String> CALLS = Set.of("call", "interview", "offer");

    public record Input(String jobId, String resumeVersionId, String appliedOn, Boolean referral, String referrer,
                        String outcome, String notes) {
    }

    public record Group(int total, int calls) {
    }

    public record Summary(int total, Group withReferral, Group withoutReferral, Map<String, Integer> byOutcome) {
    }

    private final Store store;
    private final JobService jobs;
    private final ResumeService resumes;
    private final Clock clock;

    public ApplicationService(Store store, JobService jobs, ResumeService resumes, Clock clock) {
        this.store = store;
        this.jobs = jobs;
        this.resumes = resumes;
        this.clock = clock;
    }

    public List<Application> list(String userId) {
        return store.applications.query(userId, true);
    }

    public Application create(String userId, Input in) {
        Job job = jobs.job(userId, in.jobId());
        if (in.resumeVersionId() != null) {
            resumes.version(userId, job.jobId(), in.resumeVersionId());
        }
        var now = clock.instant();
        Application a = new Application(userId, Ids.ulid(), job.jobId(), in.resumeVersionId(), job.title(), job.company(),
                date(in.appliedOn()), Boolean.TRUE.equals(in.referral()), ProofBankService.trim(in.referrer()),
                outcome(in.outcome() == null ? "no_reply" : in.outcome()), ProofBankService.trim(in.notes()), now, now);
        store.applications.put(a);
        return a;
    }

    public Application update(String userId, String applicationId, Input in) {
        Application a = get(userId, applicationId);
        Application updated = new Application(userId, applicationId, a.jobId(),
                in.resumeVersionId() != null ? in.resumeVersionId() : a.resumeVersionId(), a.jobTitle(), a.company(),
                in.appliedOn() != null ? date(in.appliedOn()) : a.appliedOn(),
                in.referral() != null ? in.referral() : a.referral(),
                in.referrer() != null ? ProofBankService.trim(in.referrer()) : a.referrer(),
                in.outcome() != null ? outcome(in.outcome()) : a.outcome(),
                in.notes() != null ? ProofBankService.trim(in.notes()) : a.notes(), a.createdAt(), clock.instant());
        store.applications.put(updated);
        return updated;
    }

    public void delete(String userId, String applicationId) {
        get(userId, applicationId);
        store.applications.delete(userId, applicationId);
    }

    public Summary summary(String userId) {
        List<Application> all = list(userId);
        int rt = 0, rc = 0, nt = 0, nc = 0;
        Map<String, Integer> byOutcome = new LinkedHashMap<>();
        for (String o : List.of("no_reply", "rejected", "call", "interview", "offer")) {
            byOutcome.put(o, 0);
        }
        for (Application a : all) {
            boolean call = CALLS.contains(a.outcome());
            if (a.referral()) {
                rt++;
                rc += call ? 1 : 0;
            } else {
                nt++;
                nc += call ? 1 : 0;
            }
            byOutcome.merge(a.outcome(), 1, Integer::sum);
        }
        return new Summary(all.size(), new Group(rt, rc), new Group(nt, nc), byOutcome);
    }

    private Application get(String userId, String id) {
        return store.applications.get(userId, id).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Application"));
    }

    private String date(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now(clock.withZone(ZoneOffset.UTC)).toString();
        }
        try {
            return LocalDate.parse(raw.strip()).toString();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad date", "Use a date like 2026-12-20.");
        }
    }

    private static String outcome(String o) {
        if (!OUTCOMES.contains(o)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad outcome", "Pick an outcome from the list.");
        }
        return o;
    }
}
