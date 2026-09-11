package com.ssams.notification.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService.NoticePublished;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.notification.config.WebPushConfiguration;
import com.ssams.notification.repository.PushSubscriptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Service
public class NoticePushService {
    private static final Logger log = LoggerFactory.getLogger(NoticePushService.class);
    private final PushSubscriptionRepository subscriptionRepository;
    private final AppUserRepository userRepository;
    private final ChildRepository childRepository;
    private final NoticeRepository noticeRepository;
    private final WebPushConfiguration.Settings settings;
    private final WebPushConfiguration.Client client;
    private final Executor executor;
    private final LocalizedMessages messages;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate readTransaction;
    private final TransactionTemplate writeTransaction;

    public NoticePushService(
            PushSubscriptionRepository subscriptionRepository,
            AppUserRepository userRepository,
            ChildRepository childRepository,
            NoticeRepository noticeRepository,
            WebPushConfiguration.Settings settings,
            WebPushConfiguration.Client client,
            @Qualifier("noticePushExecutor") Executor executor,
            LocalizedMessages messages,
            JsonMapper jsonMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.subscriptionRepository = subscriptionRepository;
        this.userRepository = userRepository;
        this.childRepository = childRepository;
        this.noticeRepository = noticeRepository;
        this.settings = settings;
        this.client = client;
        this.executor = executor;
        this.messages = messages;
        this.jsonMapper = jsonMapper;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
        this.readTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void sendAfterCommit(NoticePublished event) {
        if (!settings.enabled()) {
            return;
        }
        try {
            executor.execute(() -> sendNotice(event.noticeId()));
        } catch (RejectedExecutionException exception) {
            log.warn("notice_push outcome=capacity_rejected");
        }
    }

    private void sendNotice(long noticeId) {
        try {
            List<Long> subscriptionIds = readTransaction.execute(status -> subscriptionRepository.findAll()
                    .stream().map(subscription -> subscription.getId()).toList());
            if (subscriptionIds == null) return;
            for (long subscriptionId : subscriptionIds) {
                if (Thread.currentThread().isInterrupted()) return;
                sendOnce(noticeId, subscriptionId);
            }
        } catch (RuntimeException exception) {
            log.warn("notice_push outcome=unavailable");
        }
    }

    private void sendOnce(long noticeId, long subscriptionId) {
        try {
            Delivery delivery = readTransaction.execute(status -> currentDelivery(noticeId, subscriptionId));
            if (delivery == null) return;
            int result = client.send(delivery.endpoint(), delivery.p256dh(), delivery.auth(),
                    delivery.payload().getBytes(StandardCharsets.UTF_8));
            if (result == 404 || result == 410) {
                writeTransaction.executeWithoutResult(status -> subscriptionRepository.deleteById(subscriptionId));
            } else if (result < 200 || result >= 300) {
                log.warn("notice_push outcome=provider_rejected status={}", result);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (Exception exception) {
            // 구독 endpoint·암호키·외부 응답 원문은 로그에 남기지 않는다. 재시도하지 않는다.
            log.warn("notice_push outcome=failed");
        }
    }

    private Delivery currentDelivery(long noticeId, long subscriptionId) {
        var subscription = subscriptionRepository.findById(subscriptionId).orElse(null);
        if (subscription == null) return null;
        var parent = userRepository.findById(subscription.getUserId()).orElse(null);
        if (parent == null || parent.getRole() != UserRole.PARENT || parent.getStatus() != UserStatus.ACTIVE) {
            return null;
        }
        Long childId = childRepository.findAllByParent_IdOrderByNameAscIdAsc(parent.getId()).stream()
                .filter(child -> noticeRepository.findVisibleById(noticeId, child.getId()).isPresent())
                .map(child -> child.getId()).findFirst().orElse(null);
        if (childId == null) return null;
        var locale = SupportedLanguage.fromCodeOrKorean(parent.getPreferredLang()).locale();
        String payload = jsonMapper.writeValueAsString(Map.of(
                "title", messages.get("push.notice.title", locale),
                "body", messages.get("push.notice.body", locale),
                "url", "/parent/children/" + childId + "/notices/" + noticeId,
                "tag", "notice-" + noticeId
        ));
        return new Delivery(subscription.getEndpoint(), subscription.getP256dh(), subscription.getAuth(), payload);
    }

    private record Delivery(String endpoint, String p256dh, String auth, String payload) {
        @Override
        public String toString() {
            return "NoticePushDelivery{content=[REDACTED]}";
        }
    }
}
