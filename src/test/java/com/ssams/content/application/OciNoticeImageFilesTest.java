package com.ssams.content.application;

import com.oracle.bmc.model.BmcException;
import com.oracle.bmc.objectstorage.ObjectStorage;
import com.oracle.bmc.objectstorage.model.ListObjects;
import com.oracle.bmc.objectstorage.model.ObjectSummary;
import com.oracle.bmc.objectstorage.model.StorageTier;
import com.oracle.bmc.objectstorage.requests.DeleteObjectRequest;
import com.oracle.bmc.objectstorage.requests.GetObjectRequest;
import com.oracle.bmc.objectstorage.requests.ListObjectsRequest;
import com.oracle.bmc.objectstorage.requests.PutObjectRequest;
import com.oracle.bmc.objectstorage.responses.GetObjectResponse;
import com.oracle.bmc.objectstorage.responses.ListObjectsResponse;
import com.oracle.bmc.objectstorage.responses.PutObjectResponse;
import com.oracle.bmc.retrier.RetryConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OciNoticeImageFilesTest {

    private static final String NAMESPACE = "test-namespace";
    private static final String BUCKET = "private-photos";
    private static final String KEY = "e1680e12-f902-48a3-93d3-7c042374c7f9.png";
    private static final byte[] BYTES = "normalized image".getBytes(StandardCharsets.UTF_8);

    private final ObjectStorage client = mock(ObjectStorage.class);
    private final OciNoticeImageFiles files = new OciNoticeImageFiles(client, NAMESPACE, BUCKET);

    @Test
    void uploadUsesSingleConditionalPutWithContentIntegrityAndTracksTheCreatedKey() throws Exception {
        // given: 신규 이미지를 정상적으로 수신하는 OCI 클라이언트와 생성 키 수집기
        List<String> created = new ArrayList<>();
        when(client.putObject(any(PutObjectRequest.class))).thenAnswer(invocation -> {
            assertThat(created).isEmpty();
            return PutObjectResponse.builder().eTag("new-etag").build();
        });

        // when: 정규화된 PNG 바이트를 비공개 버킷에 저장
        files.write(KEY, BYTES, "image/png", created::add);

        // then: 지정 버킷에 덮어쓰기·자동 재시도 없는 단일 업로드 후 신규 키만 추적
        var captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(captor.capture());
        var request = captor.getValue();
        assertThat(request.getNamespaceName()).isEqualTo(NAMESPACE);
        assertThat(request.getBucketName()).isEqualTo(BUCKET);
        assertThat(request.getObjectName()).isEqualTo(KEY);
        assertThat(request.getContentLength()).isEqualTo(BYTES.length);
        assertThat(request.getContentType()).isEqualTo("image/png");
        assertThat(request.getContentMD5()).isEqualTo(
                Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(BYTES))
        );
        assertThat(request.getStorageTier()).isEqualTo(StorageTier.Standard);
        assertThat(request.getIfNoneMatch()).isEqualTo("*");
        assertThat(request.getRetryConfiguration()).isSameAs(RetryConfiguration.NO_RETRY_CONFIGURATION);
        assertThat(request.getPutObjectBody().readAllBytes()).isEqualTo(BYTES);
        assertThat(created).containsExactly(KEY);
        verify(client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void confirmedKeyCollisionNeverTracksOrDeletesTheExistingObject() {
        // given: 이미 존재하는 객체 때문에 첫 PUT을 412로 거절하는 OCI 응답
        List<String> created = new ArrayList<>();
        when(client.putObject(any(PutObjectRequest.class))).thenThrow(serviceFailure(412));

        // when: 충돌한 키에 신규 이미지를 저장
        Throwable failure = catchThrowable(() -> files.write(KEY, BYTES, "image/png", created::add));

        // then: 저장 실패로 종료하고 기존 객체를 신규 정리 대상으로 등록하거나 삭제하지 않음
        assertThat(failure).isInstanceOf(IOException.class);
        assertThat(created).isEmpty();
        verify(client, never()).deleteObject(any(DeleteObjectRequest.class));
        verify(client, never()).listObjects(any(ListObjectsRequest.class));
    }

    @Test
    void timedOutUploadTracksThePossiblyCreatedObjectBeforeAttemptingCompensation() {
        // given: 실제 업로드 성공 여부를 알 수 없는 시간 초과와 생성 키 수집기
        List<String> created = new ArrayList<>();
        when(client.putObject(any(PutObjectRequest.class))).thenThrow(
                new BmcException(true, "private diagnostic", new IOException("connection lost"), "request-id")
        );
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(invocation -> {
            assertThat(created).containsExactly(KEY);
            return null;
        });

        // when: 응답이 유실된 신규 이미지 업로드가 실패
        Throwable failure = catchThrowable(() -> files.write(KEY, BYTES, "image/png", created::add));

        // then: 모호한 신규 객체도 추적한 뒤 보상 삭제하며 원격 오류 원문을 내보내지 않음
        assertThat(failure).isInstanceOf(IOException.class).hasMessage("notice image write failed");
        assertThat(failure.getCause()).isNull();
        assertThat(created).containsExactly(KEY);
        var order = inOrder(client);
        order.verify(client).putObject(any(PutObjectRequest.class));
        order.verify(client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void failedCompensationKeepsTheUploadKeyAvailableForRollbackQueueing() {
        // given: 서버 오류로 업로드 결과가 모호하고 보상 삭제마저 실패하는 OCI 클라이언트
        List<String> created = new ArrayList<>();
        when(client.putObject(any(PutObjectRequest.class))).thenThrow(serviceFailure(500));
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(403));

        // when: 업로드 실패에 대한 즉시 정리를 시도
        Throwable failure = catchThrowable(() -> files.write(KEY, BYTES, "image/png", created::add));

        // then: 업로드 실패를 유지하면서 서비스가 롤백 삭제 큐에 넣을 키도 보존
        assertThat(failure).isInstanceOf(IOException.class).hasMessage("notice image write failed");
        assertThat(created).containsExactly(KEY);
        verify(client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void failingCreationCallbackCompensatesTheSuccessfulUploadWithoutInvokingCallbackTwice() {
        // given: 업로드는 성공하지만 생성 키 추적 콜백이 실패하는 상황
        AtomicInteger callbackCalls = new AtomicInteger();
        when(client.putObject(any(PutObjectRequest.class))).thenReturn(PutObjectResponse.builder().build());

        // when: 저장된 신규 키를 콜백으로 전달하다가 실패
        Throwable failure = catchThrowable(() -> files.write(KEY, BYTES, "image/png", key -> {
            callbackCalls.incrementAndGet();
            throw new IllegalStateException("tracking failed");
        }));

        // then: 콜백은 한 번만 호출하고 새로 업로드한 객체는 보상 삭제
        assertThat(failure).isInstanceOf(IOException.class);
        assertThat(callbackCalls).hasValue(1);
        verify(client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void openReturnsTheSdkStreamWithoutReadingOrClosingBeforeTheFacadeConsumesIt() throws Exception {
        // given: 이미지 본문 스트림을 반환하는 OCI 응답
        InputStream stream = mock(InputStream.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(GetObjectResponse.builder().inputStream(stream).contentLength(100L).build());

        // when: 지정 이미지 객체의 스트림을 연다
        InputStream opened = files.open(KEY);

        // then: 대상 버킷·키로 조회하고 상위 계층이 한도 검사와 닫기를 수행하도록 그대로 반환
        var captor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(captor.capture());
        assertThat(captor.getValue().getNamespaceName()).isEqualTo(NAMESPACE);
        assertThat(captor.getValue().getBucketName()).isEqualTo(BUCKET);
        assertThat(captor.getValue().getObjectName()).isEqualTo(KEY);
        assertThat(opened).isSameAs(stream);
        verifyNoInteractions(stream);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404, 500})
    void failedReadDoesNotExposeRemoteErrorDetails(int status) {
        // given: 객체 읽기에 권한·부재·서버 오류를 반환하는 OCI 응답
        when(client.getObject(any(GetObjectRequest.class))).thenThrow(serviceFailure(status));

        // when: 오류가 발생하는 이미지 스트림을 연다
        Throwable failure = catchThrowable(() -> files.open(KEY));

        // then: 원격 응답 원문 없이 읽기 실패만 상위 계층에 전달
        assertThat(failure).isInstanceOf(IOException.class).hasMessage("notice image read failed");
        assertThat(failure.getCause()).isNull();
    }

    @Test
    void responseWithoutAnImageStreamIsRejected() {
        // given: 본문 스트림이 없는 비정상 OCI 조회 응답
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(GetObjectResponse.builder().build());

        // when: 해당 객체의 스트림을 연다
        Throwable failure = catchThrowable(() -> files.open(KEY));

        // then: null 스트림을 반환하지 않고 읽기 실패로 처리
        assertThat(failure).isInstanceOf(IOException.class);
    }

    @Test
    void successfulDeleteUsesTheConfiguredObjectAndDoesNotListTheBucket() throws Exception {
        // given: 삭제 요청을 정상적으로 처리하는 OCI 클라이언트

        // when: 이미지 객체를 삭제
        files.delete(KEY);

        // then: 지정한 버킷의 정확한 객체만 삭제하고 불필요한 목록 조회를 하지 않음
        var captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client).deleteObject(captor.capture());
        assertThat(captor.getValue().getNamespaceName()).isEqualTo(NAMESPACE);
        assertThat(captor.getValue().getBucketName()).isEqualTo(BUCKET);
        assertThat(captor.getValue().getObjectName()).isEqualTo(KEY);
        verify(client, never()).listObjects(any(ListObjectsRequest.class));
    }

    @Test
    void delete404SucceedsOnlyAfterAnAccessibleEmptyExactKeyListing() throws Exception {
        // given: 삭제는 404지만 같은 버킷의 해당 접두사 목록을 정상 조회하면 비어 있음
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(404));
        when(client.listObjects(any(ListObjectsRequest.class))).thenReturn(listResponse(List.of()));

        // when: 이미 없는 객체의 삭제를 재시도
        files.delete(KEY);

        // then: 인증된 제한 목록으로 부재를 확인한 뒤 멱등 성공으로 처리
        var captor = ArgumentCaptor.forClass(ListObjectsRequest.class);
        verify(client).listObjects(captor.capture());
        assertThat(captor.getValue().getNamespaceName()).isEqualTo(NAMESPACE);
        assertThat(captor.getValue().getBucketName()).isEqualTo(BUCKET);
        assertThat(captor.getValue().getPrefix()).isEqualTo(KEY);
        assertThat(captor.getValue().getLimit()).isEqualTo(1);
        assertThat(captor.getValue().getDelimiter()).isNull();
    }

    @Test
    void delete404WithOnlyASimilarlyPrefixedObjectDoesNotDeleteTheOtherObject() throws Exception {
        // given: 삭제 대상은 없고 같은 접두사를 가진 다른 이름의 객체만 목록에 존재
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(404));
        when(client.listObjects(any(ListObjectsRequest.class)))
                .thenReturn(listResponse(List.of(ObjectSummary.builder().name(KEY + ".backup").build())));

        // when: 정확한 원래 이미지 키의 삭제를 재시도
        files.delete(KEY);

        // then: 다른 이름을 삭제하지 않고 정확한 대상 부재를 성공으로 처리
        var captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client).deleteObject(captor.capture());
        assertThat(captor.getValue().getObjectName()).isEqualTo(KEY);
    }

    @Test
    void delete404WithTheExactObjectStillListedRemainsAFailure() {
        // given: 삭제 응답은 404이지만 인증된 목록에는 정확한 대상 객체가 여전히 존재
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(404));
        when(client.listObjects(any(ListObjectsRequest.class)))
                .thenReturn(listResponse(List.of(ObjectSummary.builder().name(KEY).build())));

        // when: 실제 삭제 여부를 확인
        Throwable failure = catchThrowable(() -> files.delete(KEY));

        // then: 삭제 큐에서 제거되지 않도록 실패를 상위 계층에 전달
        assertThat(failure).isInstanceOf(IOException.class).hasMessage("notice image deletion failed");
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404, 500})
    void delete404WithAFailedListingDoesNotMistakeAnInaccessibleBucketForAnAbsentObject(int status) {
        // given: 삭제와 뒤이은 목록 조회 모두 권한 또는 원격 오류로 실패
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(404));
        when(client.listObjects(any(ListObjectsRequest.class))).thenThrow(serviceFailure(status));

        // when: 404 삭제 응답의 실제 부재 여부를 확인
        Throwable failure = catchThrowable(() -> files.delete(KEY));

        // then: 부재로 오인해 삭제 큐를 비우지 않고 오류 원문도 숨긴 채 실패를 유지
        assertThat(failure).isInstanceOf(IOException.class).hasMessage("notice image deletion failed");
        assertThat(failure.getCause()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 500})
    void non404DeletionErrorsRemainFailuresWithoutAnAbsenceProbe(int status) {
        // given: 인증·권한·서버 오류로 객체 삭제를 실패하는 OCI 응답
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(status));

        // when: 이미지 객체 삭제를 시도
        Throwable failure = catchThrowable(() -> files.delete(KEY));

        // then: 목록 부재 확인으로 덮지 않고 실패를 유지해 삭제 큐가 재시도할 수 있음
        assertThat(failure).isInstanceOf(IOException.class);
        verify(client, never()).listObjects(any(ListObjectsRequest.class));
    }

    @Test
    void delete404WithAMalformedListingDoesNotCountAsConfirmedAbsence() {
        // given: 삭제는 404이고 목록 조회는 객체 배열 없는 불완전 응답을 반환
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(serviceFailure(404));
        when(client.listObjects(any(ListObjectsRequest.class)))
                .thenReturn(ListObjectsResponse.builder().listObjects(ListObjects.builder().build()).build());

        // when: 삭제 대상 부재를 확인하려고 시도
        Throwable failure = catchThrowable(() -> files.delete(KEY));

        // then: 확인 불가능한 응답을 빈 목록으로 취급하지 않고 삭제 실패를 유지
        assertThat(failure).isInstanceOf(IOException.class);
    }

    private static BmcException serviceFailure(int status) {
        return new BmcException(status, "RemoteFailure", "private diagnostic", "request-id");
    }

    private static ListObjectsResponse listResponse(List<ObjectSummary> objects) {
        return ListObjectsResponse.builder().listObjects(ListObjects.builder().objects(objects).build()).build();
    }
}
