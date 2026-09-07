package com.ssams.content.application;

import com.ssams.content.repository.NoticeImageDeletionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Service
public class NoticeImageCleanup {

    private static final Logger log = LoggerFactory.getLogger(NoticeImageCleanup.class);
    private final NoticeImageStorage storage;
    private final NoticeImageDeletionRepository deletionRepository;
    private final TransactionTemplate retryTransaction;

    public NoticeImageCleanup(NoticeImageStorage storage, NoticeImageDeletionRepository deletionRepository,
                              PlatformTransactionManager transactionManager) {
        this.storage = storage;
        this.deletionRepository = deletionRepository;
        this.retryTransaction = new TransactionTemplate(transactionManager);
        this.retryTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void deleteCommittedFiles(List<String> keys) {
        for (String key : keys) {
            try {
                storage.delete(key);
                retryTransaction.executeWithoutResult(status -> deletionRepository.complete(key));
            } catch (RuntimeException exception) {
                // 저장 키나 파일 경로가 들어갈 수 있는 예외 원문은 로그에 남기지 않는다.
                log.warn("Notice image deletion remains pending for retry");
            }
        }
    }

    public void discardRolledBackFiles(List<String> keys) {
        for (String key : keys) {
            try {
                storage.delete(key);
            } catch (RuntimeException exception) {
                try {
                    retryTransaction.executeWithoutResult(status -> deletionRepository.enqueue(key));
                    log.warn("Rolled-back notice image deletion queued for retry");
                } catch (RuntimeException queueFailure) {
                    log.error("Could not queue a rolled-back notice image deletion");
                }
            }
        }
    }

    public void retryPendingDeletions() {
        List<String> keys = retryTransaction.execute(status -> deletionRepository.findPending());
        if (keys != null) deleteCommittedFiles(keys);
    }
}
