package com.resumetailor.integration;

import com.resumetailor.config.AppProperties;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "app.storage.mode", havingValue = "s3", matchIfMissing = true)
public class S3FileStorage implements FileStorage {

    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;

    public S3FileStorage(S3Client s3, S3Presigner presigner, AppProperties props) {
        if (!StringUtils.hasText(props.storage().bucket())) {
            throw new IllegalStateException("app.storage.bucket (BUCKET) is required when app.storage.mode=s3");
        }
        this.s3 = s3;
        this.presigner = presigner;
        this.bucket = props.storage().bucket();
    }

    @Override
    public Upload presignUpload(String key, String contentType) {
        var request = presigner.presignPutObject(b -> b.signatureDuration(UPLOAD_TTL)
                .putObjectRequest(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build()));
        return new Upload(key, request.url().toString(), Map.of("Content-Type", contentType), UPLOAD_TTL.toSeconds());
    }

    @Override
    public byte[] read(String key) {
        try {
            return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        } catch (NoSuchKeyException e) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Missing object");
        }
    }

    @Override
    public long size(String key) {
        try {
            return s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).contentLength();
        } catch (NoSuchKeyException e) {
            return -1;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return -1;
            }
            throw e;
        }
    }

    @Override
    public void write(String key, byte[] bytes, String contentType) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                RequestBody.fromBytes(bytes));
    }

    @Override
    public String downloadUrl(String key, String filename, Duration ttl) {
        return presigner.presignGetObject(b -> b.signatureDuration(ttl).getObjectRequest(GetObjectRequest.builder()
                .bucket(bucket).key(key)
                .responseContentDisposition("attachment; filename=\"" + filename + "\"").build())).url().toString();
    }
}
