package com.resumetailor.integration;

import com.resumetailor.config.AppProperties;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * Local stand-in for S3: files under app.storage.local-dir, served by {@code FilesController} at
 * /api/files/{token}. The token is HMAC-signed (with jwt-secret) and says which key, which
 * operation and until when, like a presigned URL.
 */
@Component
@ConditionalOnProperty(name = "app.storage.mode", havingValue = "local")
public class LocalFileStorage implements FileStorage {

    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    /** A verified token. op: put | get. */
    public record Grant(String key, String op, String contentType, String filename) {
    }

    private final Path root;
    private final SecretProvider secrets;
    private final Clock clock;

    public LocalFileStorage(AppProperties props, SecretProvider secrets, Clock clock) {
        this.root = Path.of(props.storage().localDir()).toAbsolutePath().normalize();
        this.secrets = secrets;
        this.clock = clock;
    }

    @Override
    public Upload presignUpload(String key, String contentType) {
        String token = sign(key, "put", contentType, "", UPLOAD_TTL);
        return new Upload(key, "/api/files/" + token, Map.of("Content-Type", contentType), UPLOAD_TTL.toSeconds());
    }

    @Override
    public byte[] read(String key) {
        Path path = resolve(key);
        if (!Files.isRegularFile(path)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Missing file");
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public long size(String key) {
        Path path = resolve(key);
        try {
            return Files.isRegularFile(path) ? Files.size(path) : -1;
        } catch (IOException e) {
            return -1;
        }
    }

    @Override
    public void write(String key, byte[] bytes, String contentType) {
        Path path = resolve(key);
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String downloadUrl(String key, String filename, Duration ttl) {
        return "/api/files/" + sign(key, "get", "", filename, ttl);
    }

    public Grant verify(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 2) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Bad file token");
        }
        byte[] expected = hmac(parts[0]);
        if (!MessageDigest.isEqual(expected, B64D.decode(parts[1]))) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Bad file token signature");
        }
        String[] fields = new String(B64D.decode(parts[0]), StandardCharsets.UTF_8).split("\n", -1);
        if (fields.length != 5 || Long.parseLong(fields[4]) < clock.instant().getEpochSecond()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Expired file token");
        }
        return new Grant(fields[0], fields[1], fields[2], fields[3]);
    }

    private String sign(String key, String op, String contentType, String filename, Duration ttl) {
        long expires = clock.instant().plus(ttl).getEpochSecond();
        String payload = B64.encodeToString(String.join("\n", key, op, contentType, filename, Long.toString(expires))
                .getBytes(StandardCharsets.UTF_8));
        return payload + "." + B64.encodeToString(hmac(payload));
    }

    private byte[] hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(("files:" + secrets.get(SecretProvider.JWT_SECRET))
                    .getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path resolve(String key) {
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad key");
        }
        return path;
    }
}
