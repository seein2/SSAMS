package com.ssams.notification.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService.NoticePublished;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.notification.config.WebPushConfiguration;
import com.ssams.notification.domain.PushSubscription;
import com.ssams.notification.repository.PushSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NoticePushServiceTest {
    private final PushSubscriptionRepository subscriptions = mock(PushSubscriptionRepository.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final ChildRepository children = mock(ChildRepository.class);
    private final NoticeRepository notices = mock(NoticeRepository.class);
    private final WebPushConfiguration.Client client = mock(WebPushConfiguration.Client.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final List<Runnable> pending = new ArrayList<>();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final WebPushConfiguration.Settings settings =
            new WebPushConfiguration.Settings("public", "private", "mailto:ops@example.com");
    private NoticePushService service;

    @BeforeEach
    void setUp() {
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        service = service(pending::add);
    }

    @Test
    void disabledPushDoesNotSubmitThePublishedNotice() {
        // given: VAPID 키가 없어 푸시가 비활성인 서비스
        service = service(pending::add, new WebPushConfiguration.Settings(null, null, null));

        // when: 커밋된 신규 공지 이벤트를 수신
        service.sendAfterCommit(new NoticePublished(10L));

        // then: 발송 작업을 제출하거나 구독을 조회하지 않음
        assertThat(pending).isEmpty();
        verifyNoInteractions(subscriptions, client);
    }

    @Test
    void optedInDeviceReceivesOneGenericNoticeWhenSiblingsAreBothVisible() throws Exception {
        // given: 공지를 볼 수 있는 두 자녀와 구독 기기 하나를 가진 활성 학부모
        eligibleDevice(1L, 20L, "ko", 30L, 31L);
        when(client.send(any(), any(), any(), any())).thenReturn(201);

        // when: 신규 공지 커밋 후 백그라운드 발송을 실행
        commitAndRun();

        // then: 형제 수와 무관하게 한 번만 보내고 일반 문구와 첫 대상 상세 주소를 포함
        ArgumentCaptor<byte[]> payload = ArgumentCaptor.forClass(byte[].class);
        verify(client).send(eq("https://fcm.googleapis.com/wp/device-1"), eq("p256dh-1"),
                eq("auth-1"), payload.capture());
        assertThat(jsonMapper.readTree(payload.getValue()))
                .isEqualTo(jsonMapper.readTree("{\"title\":\"Grow Up\",\"body\":\"새 공지가 등록됐어요.\","
                        + "\"url\":\"/parent/children/30/notices/10\",\"tag\":\"notice-10\"}"));
        verify(notices, never()).findVisibleById(10L, 31L);
    }

    @Test
    void sendUsesTheParentsCurrentEnglishPreference() throws Exception {
        // given: 영어를 선택한 활성 학부모와 공지 대상 자녀
        eligibleDevice(1L, 20L, "en", 30L);

        // when: 공지 저장 후 해당 기기에 한 번 발송
        commitAndRun();

        // then: 제목과 본문 원문 없이 영어 일반 알림 문구를 전송
        ArgumentCaptor<byte[]> payload = ArgumentCaptor.forClass(byte[].class);
        verify(client).send(any(), any(), any(), payload.capture());
        assertThat(new String(payload.getValue(), StandardCharsets.UTF_8))
                .contains("A new notice has been posted.");
    }

    @Test
    void subscriptionRemovedWhileQueuedIsNotSent() {
        // given: 공지 커밋 시 발송 작업이 대기 중인 구독 기기
        eligibleDevice(1L, 20L, "ko", 30L);
        commit();
        when(subscriptions.findById(1L)).thenReturn(Optional.empty());

        // when: 그 사이 수신 해제된 기기를 발송 직전에 다시 조회
        runPending();

        // then: 오래된 조회 결과로 알림을 전송하지 않음
        verifyNoInteractions(client);
    }

    @Test
    void inactiveParentIsSkippedBeforeSend() {
        // given: 공지 발송 전 계정이 비활성으로 전환된 학부모
        AppUser parent = eligibleDevice(1L, 20L, "ko", 30L);
        when(parent.getStatus()).thenReturn(UserStatus.SUSPENDED);

        // when: 신규 공지 발송 작업을 실행
        commitAndRun();

        // then: 비활성 학부모 기기에 알림을 보내지 않음
        verifyNoInteractions(client);
    }

    @Test
    void removedChildOwnershipPreventsSending() {
        // given: 발송 대기 중 모든 자녀 연결이 해제된 학부모
        eligibleDevice(1L, 20L, "ko", 30L);
        when(children.findAllByParent_IdOrderByNameAscIdAsc(20L)).thenReturn(List.of());

        // when: 공지 발송 직전 현재 자녀 소유권을 조회
        commitAndRun();

        // then: 현재 열람 가능한 자녀가 없어 알림을 보내지 않음
        verifyNoInteractions(client);
    }

    @Test
    void deletedOrNoLongerVisibleNoticeIsNotSent() {
        // given: 저장 후 삭제되었거나 대상에서 제외된 공지
        eligibleDevice(1L, 20L, "ko", 30L);
        when(notices.findVisibleById(10L, 30L)).thenReturn(Optional.empty());

        // when: 신규 공지 발송 작업에서 공개 범위를 재확인
        commitAndRun();

        // then: 해당 기기에 공지 알림을 보내지 않음
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void expiredProviderSubscriptionIsRemoved(int status) throws Exception {
        // given: 구독 만료 응답을 반환하는 푸시 제공자
        eligibleDevice(1L, 20L, "ko", 30L);
        when(client.send(any(), any(), any(), any())).thenReturn(status);

        // when: 구독 기기에 한 번 발송
        commitAndRun();

        // then: 만료 구독을 삭제하고 추가 전송하지 않음
        verify(subscriptions).deleteById(1L);
        verify(client).send(any(), any(), any(), any());
    }

    @Test
    void providerFailureIsNotRetriedAndDoesNotStopNextDevice() throws Exception {
        // given: 첫 기기 전송만 실패하는 두 구독 기기
        eligibleDevice(1L, 20L, "ko", 30L);
        PushSubscription first = subscriptions.findById(1L).orElseThrow();
        PushSubscription second = subscription(2L, 20L);
        when(subscriptions.findAll()).thenReturn(List.of(first, second));
        when(client.send(eq("https://fcm.googleapis.com/wp/device-1"), any(), any(), any()))
                .thenThrow(new IOException("provider failure"));

        // when: 공지 발송 작업을 실행
        commitAndRun();

        // then: 실패 기기는 재시도하지 않고 다음 기기를 한 번 전송
        verify(client).send(eq("https://fcm.googleapis.com/wp/device-1"), any(), any(), any());
        verify(client).send(eq("https://fcm.googleapis.com/wp/device-2"), any(), any(), any());
        verify(subscriptions, never()).deleteById(any());
    }

    @Test
    void fullWorkerQueueDoesNotFailTheCommittedNotice() {
        // given: 처리 용량을 초과해 새 작업을 거부하는 발송 실행기
        service = service(task -> { throw new RejectedExecutionException(); });

        // when: 공지가 성공적으로 커밋된 후 발송 작업을 제출
        // then: 발송 거부가 이미 저장된 공지의 성공 응답을 실패로 바꾸지 않음
        assertThatCode(() -> service.sendAfterCommit(new NoticePublished(10L))).doesNotThrowAnyException();
        verifyNoInteractions(client);
    }

    private NoticePushService service(Executor executor) {
        return service(executor, settings);
    }

    private NoticePushService service(Executor executor, WebPushConfiguration.Settings pushSettings) {
        var source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new NoticePushService(subscriptions, users, children, notices,
                pushSettings, client, executor, new LocalizedMessages(source), jsonMapper, transactions);
    }

    private AppUser eligibleDevice(long id, long parentId, String language, Long... childIds) {
        PushSubscription subscription = subscription(id, parentId);
        when(subscriptions.findAll()).thenReturn(List.of(subscription));
        AppUser parent = mock(AppUser.class);
        when(parent.getId()).thenReturn(parentId);
        when(parent.getRole()).thenReturn(UserRole.PARENT);
        when(parent.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(parent.getPreferredLang()).thenReturn(language);
        when(users.findById(parentId)).thenReturn(Optional.of(parent));
        List<Child> ownedChildren = new ArrayList<>();
        for (long childId : childIds) {
            Child child = mock(Child.class);
            when(child.getId()).thenReturn(childId);
            ownedChildren.add(child);
            when(notices.findVisibleById(10L, childId)).thenReturn(Optional.of(mock(Notice.class)));
        }
        when(children.findAllByParent_IdOrderByNameAscIdAsc(parentId)).thenReturn(ownedChildren);
        return parent;
    }

    private PushSubscription subscription(long id, long parentId) {
        PushSubscription subscription = mock(PushSubscription.class);
        when(subscription.getId()).thenReturn(id);
        when(subscription.getUserId()).thenReturn(parentId);
        when(subscription.getEndpoint()).thenReturn("https://fcm.googleapis.com/wp/device-" + id);
        when(subscription.getP256dh()).thenReturn("p256dh-" + id);
        when(subscription.getAuth()).thenReturn("auth-" + id);
        when(subscriptions.findById(id)).thenReturn(Optional.of(subscription));
        return subscription;
    }

    private void commit() {
        service.sendAfterCommit(new NoticePublished(10L));
    }

    private void commitAndRun() {
        commit();
        runPending();
    }

    private void runPending() {
        List<Runnable> tasks = List.copyOf(pending);
        pending.clear();
        tasks.forEach(Runnable::run);
    }
}
