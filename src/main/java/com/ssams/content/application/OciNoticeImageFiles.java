package com.ssams.content.application;

import com.oracle.bmc.model.BmcException;
import com.oracle.bmc.objectstorage.ObjectStorage;
import com.oracle.bmc.objectstorage.model.StorageTier;
import com.oracle.bmc.objectstorage.requests.DeleteObjectRequest;
import com.oracle.bmc.objectstorage.requests.GetObjectRequest;
import com.oracle.bmc.objectstorage.requests.ListObjectsRequest;
import com.oracle.bmc.objectstorage.requests.PutObjectRequest;
import com.oracle.bmc.retrier.RetryConfiguration;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.function.Consumer;

final class OciNoticeImageFiles implements NoticeImageFiles {

    private final ObjectStorage client;
    private final String namespace;
    private final String bucket;

    OciNoticeImageFiles(ObjectStorage client, String namespace, String bucket) {
        this.client = client;
        this.namespace = namespace;
        this.bucket = bucket;
    }

    @Override
    public void write(String key, byte[] bytes, String contentType, Consumer<String> onCreated)
            throws IOException {
        PutObjectRequest request = PutObjectRequest.builder()
                .namespaceName(namespace)
                .bucketName(bucket)
                .objectName(key)
                .putObjectBody(new ByteArrayInputStream(bytes))
                .contentLength((long) bytes.length)
                .contentType(contentType)
                .contentMD5(contentMd5(bytes))
                .storageTier(StorageTier.Standard)
                .ifNoneMatch("*")
                // 재시도 후 412가 최초 키 충돌인지 응답이 유실된 신규 업로드인지 모호해지지 않게 한다.
                .retryConfiguration(RetryConfiguration.NO_RETRY_CONFIGURATION)
                .build();

        boolean uploadFailed = false;
        try {
            client.putObject(request);
        } catch (RuntimeException exception) {
            if (isServiceStatus(exception, 412)) {
                // 덮어쓰기를 거절한 기존 객체는 신규 파일 정리 대상으로 등록하지 않는다.
                throw new IOException("notice image write failed");
            }
            uploadFailed = true;
        }

        try {
            // 응답 유실·시간 초과도 실제 저장됐을 수 있으므로 트랜잭션 롤백 정리에 포함한다.
            onCreated.accept(key);
        } catch (RuntimeException exception) {
            discardFailedUpload(key);
            throw new IOException("notice image write failed");
        }
        if (uploadFailed) {
            discardFailedUpload(key);
            throw new IOException("notice image write failed");
        }
    }

    @Override
    public InputStream open(String key) throws IOException {
        try {
            var response = client.getObject(GetObjectRequest.builder()
                    .namespaceName(namespace)
                    .bucketName(bucket)
                    .objectName(key)
                    .build());
            if (response == null || response.getInputStream() == null) {
                throw new IOException("notice image read failed");
            }
            return response.getInputStream();
        } catch (RuntimeException exception) {
            throw new IOException("notice image read failed");
        }
    }

    @Override
    public void delete(String key) throws IOException {
        try {
            client.deleteObject(DeleteObjectRequest.builder()
                    .namespaceName(namespace)
                    .bucketName(bucket)
                    .objectName(key)
                    .build());
        } catch (RuntimeException exception) {
            if (!isServiceStatus(exception, 404) || !isAbsentFromAccessibleBucket(key)) {
                throw new IOException("notice image deletion failed");
            }
        }
    }

    private boolean isAbsentFromAccessibleBucket(String key) throws IOException {
        try {
            // OCI의 404에는 권한 부족도 포함되므로 인증된 목록 조회로 정확한 키의 부재를 확인한다.
            var response = client.listObjects(ListObjectsRequest.builder()
                    .namespaceName(namespace)
                    .bucketName(bucket)
                    .prefix(key)
                    .limit(1)
                    .build());
            if (response == null || response.getListObjects() == null
                    || response.getListObjects().getObjects() == null) {
                throw new IOException("notice image deletion failed");
            }
            // 정확한 키는 자신을 접두사로 하는 다른 키보다 먼저 정렬된다.
            for (var object : response.getListObjects().getObjects()) {
                if (object == null || object.getName() == null || key.equals(object.getName())) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException exception) {
            throw new IOException("notice image deletion failed");
        }
    }

    private void discardFailedUpload(String key) {
        try {
            delete(key);
        } catch (IOException | RuntimeException ignored) {
            // onCreated로 추적한 키는 서비스의 롤백 정리와 영속 삭제 큐가 다시 처리한다.
        }
    }

    private static boolean isServiceStatus(RuntimeException exception, int status) {
        return exception instanceof BmcException serviceException
                && !serviceException.isTimeout()
                && !serviceException.isClientSide()
                && serviceException.getStatusCode() == status;
    }

    private static String contentMd5(byte[] bytes) throws IOException {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("notice image write failed");
        }
    }
}
