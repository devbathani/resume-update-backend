package com.resumetailor.service;

import com.resumetailor.integration.FileStorage;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;

/** Presigned uploads under uploads/{userId}/ (TECHNICAL_PLAN.md §2.6). */
@Service
public class UploadService {

    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final Map<String, Set<String>> TYPES = Map.of(
            "jd-screenshot", Set.of("image/png", "image/jpeg", "image/webp"),
            "resume-pdf", Set.of("application/pdf"));

    private final FileStorage storage;

    public UploadService(FileStorage storage) {
        this.storage = storage;
    }

    public FileStorage.Upload start(String userId, String purpose, String contentType, long size) {
        Set<String> allowed = TYPES.get(purpose);
        if (allowed == null || contentType == null || !allowed.contains(contentType)) {
            throw new ApiException(ErrorCode.UNSUPPORTED_FILE);
        }
        if (size <= 0 || size > MAX_BYTES) {
            throw new ApiException(ErrorCode.FILE_TOO_LARGE);
        }
        return storage.presignUpload("uploads/" + userId + "/" + Ids.ulid(), contentType);
    }

    /** Checks an upload key belongs to the user and the file exists within the size limit. */
    public void requireOwned(String userId, String key) {
        if (key == null || !key.startsWith("uploads/" + userId + "/") || key.contains("..")) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Foreign or bad upload key");
        }
        long size = storage.size(key);
        if (size < 0) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Upload missing", "The upload was not found. Try again.");
        }
        if (size > MAX_BYTES) {
            throw new ApiException(ErrorCode.FILE_TOO_LARGE);
        }
    }

    /** Reads an uploaded file after checking it belongs to the user and is within the size limit. */
    public byte[] read(String userId, String key) {
        if (key == null || !key.startsWith("uploads/" + userId + "/") || key.contains("..")) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Foreign or bad upload key");
        }
        long size = storage.size(key);
        if (size < 0) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Upload missing", "The upload was not found. Try again.");
        }
        if (size > MAX_BYTES) {
            throw new ApiException(ErrorCode.FILE_TOO_LARGE);
        }
        return storage.read(key);
    }
}
