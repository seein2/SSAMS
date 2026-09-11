package com.ssams.notification.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeCommand;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.notification.config.WebPushConfiguration;
import com.ssams.notification.repository.PushSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class NoticePushServiceIntegrationTest {
    @Autowired AdminNoticeService noticeService;
    @Autowired NoticeRepository notices;
    @Autowired PushSubscriptionService subscriptionService;
    @Autowired PushSubscriptionRepository subscriptions;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean WebPushConfiguration.Settings settings;
    @MockitoBean WebPushConfiguration.Client client;
    @MockitoBean(name = "noticePushExecutor") ThreadPoolExecutor executor;

    private final List<Runnable> pending = new ArrayList<>();

    @BeforeEach
    void prepare() throws Exception {
        subscriptions.deleteAllInBatch();
        notices.deleteAll();
        pending.clear();
        when(settings.enabled()).thenReturn(true);
        when(client.send(any(), any(), any(), any())).thenReturn(201);
        doAnswer(invocation -> {
            pending.add(invocation.getArgument(0, Runnable.class));
            return null;
        }).when(executor).execute(any(Runnable.class));
    }

    @Test
    void committedNoticeSubmitsOneSendForThePersistedSubscription() throws Exception {
        // given: 활성 관리자와 자녀를 가진 수신 동의 학부모의 실제 DB 구독
        long adminId = subscribedAudience();

        // when: 공지 등록 유스케이스가 DB 트랜잭션을 커밋하고 발송 작업을 실행
        long noticeId = noticeService.create(adminId, command("새 공지"));
        assertThat(pending).hasSize(1);
        runPending();

        // then: 공지가 저장되고 구독 기기에 한 번만 알림을 전달
        assertThat(notices.findById(noticeId)).isPresent();
        verify(client).send(any(), any(), any(), any());
        assertThat(pending).isEmpty();
    }

    @Test
    void rolledBackNoticeDoesNotSubmitOrSendNotification() {
        // given: 공지 저장을 포함하는 상위 트랜잭션과 수신 동의 학부모
        long adminId = subscribedAudience();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        // when: 공지 등록 이후 상위 트랜잭션 전체를 롤백
        Long noticeId = transaction.execute(status -> {
            long createdId = noticeService.create(adminId, command("롤백할 공지"));
            status.setRollbackOnly();
            return createdId;
        });

        // then: 공지는 DB에 남지 않고 발송 작업이나 외부 호출도 없음
        assertThat(noticeId).isNotNull();
        assertThat(notices.findById(noticeId)).isEmpty();
        assertThat(pending).isEmpty();
        verifyNoInteractions(client);
    }

    @Test
    void noticeUpdateDoesNotSendAnotherNotification() throws Exception {
        // given: 신규 등록 알림 발송이 완료된 공지
        long adminId = subscribedAudience();
        long noticeId = noticeService.create(adminId, command("처음 공지"));
        runPending();
        long version = notices.findById(noticeId).orElseThrow().getVersion();

        // when: 관리자가 기존 공지를 수정
        noticeService.update(adminId, noticeId, version, command("수정한 공지"));
        runPending();

        // then: 내용만 수정되고 신규 등록 때의 한 번 외에는 알림을 보내지 않음
        assertThat(notices.findById(noticeId).orElseThrow().getTitle()).isEqualTo("수정한 공지");
        verify(client).send(any(), any(), any(), any());
        assertThat(pending).isEmpty();
    }

    @Test
    void externalSendFailureDoesNotUndoTheCommittedNotice() throws Exception {
        // given: 전송 실패를 반환하는 푸시 클라이언트와 수신 동의 학부모
        long adminId = subscribedAudience();
        when(client.send(any(), any(), any(), any())).thenThrow(new IOException("provider unavailable"));

        // when: 공지는 정상 저장한 뒤 백그라운드 전송에서 외부 장애가 발생
        long noticeId = noticeService.create(adminId, command("유지할 공지"));
        assertThatCode(this::runPending).doesNotThrowAnyException();

        // then: 저장한 공지를 유지하며 실패한 발송은 한 번으로 끝남
        assertThat(notices.findById(noticeId).orElseThrow().getTitle()).isEqualTo("유지할 공지");
        verify(client).send(any(), any(), any(), any());
        assertThat(pending).isEmpty();
    }

    private long subscribedAudience() {
        AppUser admin = users.saveAndFlush(AppUser.createAdmin(
                "push-admin-" + UUID.randomUUID(), "{noop}password", "관리자"));
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation("push-parent-" + UUID.randomUUID(), "{noop}password");
        users.saveAndFlush(parent);
        children.saveAndFlush(Child.create(parent, "공지 대상 자녀"));
        byte[] publicKey = new byte[65];
        publicKey[0] = 4;
        subscriptionService.subscribe(parent.getId(), null,
                "https://fcm.googleapis.com/wp/" + UUID.randomUUID(),
                Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey),
                Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]));
        return admin.getId();
    }

    private static NoticeCommand command(String title) {
        return new NoticeCommand(title, "학부모가 로그인해서 볼 본문", Notice.Audience.ALL, List.of(), false);
    }

    private void runPending() {
        List<Runnable> tasks = List.copyOf(pending);
        pending.clear();
        tasks.forEach(Runnable::run);
    }
}
