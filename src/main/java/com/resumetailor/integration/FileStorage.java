package com.resumetailor.integration;

import java.time.Duration;
import java.util.Map;

/** Uploads go straight from the browser to storage; downloads use short-lived URLs (TECHNICAL_PLAN.md §2.5–2.6). */
public interface FileStorage {

    /** headers must be sent with the PUT exactly as given. */
    record Upload(String key, String url, Map<String, String> headers, long expiresIn) {
    }

    Upload presignUpload(String key, String contentType);

    /** @throws com.resumetailor.web.error.ApiException NOT_FOUND when missing */
    byte[] read(String key);

    /** @return -1 when missing */
    long size(String key);

    void write(String key, byte[] bytes, String contentType);

    String downloadUrl(String key, String filename, Duration ttl);
}
