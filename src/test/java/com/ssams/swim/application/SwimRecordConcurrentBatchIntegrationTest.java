package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.SwimRecordService.BatchCommand;
import com.ssams.swim.application.SwimRecordService.Entry;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.schedule.official-holiday.service-key="
})
class SwimRecordConcurrentBatchIntegrationTest {

    @Autowired
    SwimRecordService recordService;

    @MockitoSpyBean
    SwimRecordRepository recordRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.update("DELETE FROM swim_record");
        jdbcTemplate.update("DELETE FROM account_invitation");
        childRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    @Test
    void concurrentNewRecordsForDifferentStudentsBothCommitAfterCheckingEmptyKeys() throws Exception {
        // given: 빈 기록 테이블에서 서로 다른 두 학생의 신규 결과를 입력하는 요청
        AppUser actor = userRepository.save(AppUser.createAdmin("gap-admin", "{noop}password", "관리자"));
        AppUser parent = userRepository.save(AppUser.createInvitedParent("학부모", null, null));
        Child firstChild = childRepository.save(Child.create(parent, "첫 학생"));
        Child secondChild = childRepository.save(Child.create(parent, "둘째 학생"));
        var measuredOn = recordService.today();
        CountDownLatch checkedEmptyKeys = new CountDownLatch(2);
        var repositoryAnswer = mockingDetails(recordRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            Object currentRows = repositoryAnswer.answer(invocation);
            checkedEmptyKeys.countDown();
            if (!checkedEmptyKeys.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("both empty record checks did not finish in time");
            }
            return currentRows;
        }).when(recordRepository).findForUpdate(anyCollection(), eq(measuredOn), eq(FREESTYLE), eq(50));
        var executor = Executors.newFixedThreadPool(2);

        // when: 두 트랜잭션이 부재 키 조회를 모두 마친 뒤 INSERT를 동시에 진행
        var first = executor.submit(() -> recordService.saveBatch(actor.getId(),
                new BatchCommand(measuredOn, FREESTYLE, 50,
                        List.of(new Entry(firstChild.getId(), null, null, 80_000)))));
        var second = executor.submit(() -> recordService.saveBatch(actor.getId(),
                new BatchCommand(measuredOn, FREESTYLE, 50,
                        List.of(new Entry(secondChild.getId(), null, null, 81_000)))));
        try {
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 무관한 학생의 신규 기록은 인덱스 gap 교착 없이 둘 다 저장
        assertThat(recordRepository.count()).isEqualTo(2);
    }
}
