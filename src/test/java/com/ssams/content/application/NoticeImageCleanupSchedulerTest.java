package com.ssams.content.application;

import com.ssams.content.repository.NoticeImageDeletionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class NoticeImageCleanupSchedulerTest {

    private static final String KEY = "e1680e12-f902-48a3-93d3-7c042374c7f9.png";

    @Test
    void scheduledRetryDeletesPendingImagesAndChecksAgainOnTheNextTick() {
        // given: 삭제 대기 한 건이 있고 이후에는 빈 목록을 반환하는 저장소와 짧은 예약 간격
        NoticeImageStorage storage = mock(NoticeImageStorage.class);
        NoticeImageDeletionRepository repository = mock(NoticeImageDeletionRepository.class);
        when(repository.findPending()).thenReturn(List.of(KEY)).thenReturn(List.of());
        var runner = scheduledCleanup(storage, repository);

        // when: 실제 스케줄러를 포함하는 Spring 컨텍스트를 시작
        runner.run(context -> {
            // then: 별도 직접 호출 없이 대기 사진을 삭제·완료 처리하고 다음 예약에서도 목록을 조회
            assertThat(context).hasNotFailed();
            verify(repository, timeout(2_000).atLeast(2)).findPending();
            verify(storage).delete(KEY);
            verify(repository).complete(KEY);
        });
    }

    @Test
    void databaseFailureDoesNotExposeDetailsOrStopTheNextScheduledRetry(CapturedOutput output) {
        // given: 첫 삭제 대기 조회는 민감한 DB 오류로 실패하지만 다음 조회에서는 대기 사진을 반환
        NoticeImageStorage storage = mock(NoticeImageStorage.class);
        NoticeImageDeletionRepository repository = mock(NoticeImageDeletionRepository.class);
        when(repository.findPending())
                .thenThrow(new IllegalStateException("private database diagnostic"))
                .thenReturn(List.of(KEY))
                .thenReturn(List.of());
        var runner = scheduledCleanup(storage, repository);

        // when: 예약 작업을 시작하고 첫 DB 실패 이후의 예약 실행까지 기다림
        runner.run(context -> {
            // then: 다음 실행에서 사진과 대기를 정리하고 원격 오류 원문이나 예약 작업 스택을 노출하지 않음
            assertThat(context).hasNotFailed();
            verify(repository, timeout(2_000)).complete(KEY);
            verify(storage).delete(KEY);
            assertThat(output.getAll())
                    .contains("Notice image deletion retry could not load pending records")
                    .doesNotContain("private database diagnostic", "Unexpected error occurred in scheduled task");
        });
    }

    private static ApplicationContextRunner scheduledCleanup(
            NoticeImageStorage storage, NoticeImageDeletionRepository repository
    ) {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(invocation -> new SimpleTransactionStatus());
        return new ApplicationContextRunner()
                .withUserConfiguration(SchedulingConfiguration.class)
                .withPropertyValues("ssams.notice.images.cleanup-delay=PT0.025S")
                .withBean(NoticeImageStorage.class, () -> storage)
                .withBean(NoticeImageDeletionRepository.class, () -> repository)
                .withBean(PlatformTransactionManager.class, () -> transactions);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    @Import(NoticeImageCleanup.class)
    static class SchedulingConfiguration { }
}
