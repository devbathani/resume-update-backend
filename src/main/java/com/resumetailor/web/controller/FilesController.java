package com.resumetailor.web.controller;

import com.resumetailor.integration.LocalFileStorage;
import com.resumetailor.service.UploadService;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;

/** Local storage only: the targets of LocalFileStorage's signed URLs. */
@RestController
@ConditionalOnProperty(name = "app.storage.mode", havingValue = "local")
public class FilesController {

    private final LocalFileStorage storage;

    public FilesController(LocalFileStorage storage) {
        this.storage = storage;
    }

    @PutMapping("/api/files/{token}")
    public ResponseEntity<Void> put(@PathVariable String token, HttpServletRequest request) throws IOException {
        LocalFileStorage.Grant grant = storage.verify(token);
        if (!"put".equals(grant.op())) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Wrong operation");
        }
        String contentType = request.getContentType();
        if (contentType == null || !contentType.startsWith(grant.contentType())) {
            throw new ApiException(ErrorCode.UNSUPPORTED_FILE, "Content-Type mismatch");
        }
        try (InputStream in = request.getInputStream()) {
            byte[] bytes = in.readNBytes((int) UploadService.MAX_BYTES + 1);
            if (bytes.length > UploadService.MAX_BYTES) {
                throw new ApiException(ErrorCode.FILE_TOO_LARGE);
            }
            storage.write(grant.key(), bytes, grant.contentType());
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/api/files/{token}")
    public ResponseEntity<byte[]> get(@PathVariable String token) {
        LocalFileStorage.Grant grant = storage.verify(token);
        if (!"get".equals(grant.op())) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Wrong operation");
        }
        byte[] bytes = storage.read(grant.key());
        MediaType type = grant.key().endsWith(".pdf") ? MediaType.APPLICATION_PDF : MediaType.APPLICATION_OCTET_STREAM;
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + grant.filename() + "\"")
                .body(bytes);
    }
}
