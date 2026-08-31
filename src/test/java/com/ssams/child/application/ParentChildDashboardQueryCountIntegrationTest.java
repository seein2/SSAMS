package com.ssams.child.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학부모 자녀 대시보드 쿼리 수 통합 테스트")
class ParentChildDashboardQueryCountIntegrationTest {

    private static final int CHILD_COUNT = 15;
    private static final long MAX_DASHBOARD_QUERY_COUNT = 3L;

    @Autowired
    ParentChildDashboardService dashboardService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void cleanDatabase() {
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("자녀가 1명에서 15명으로 늘어도 조회 쿼리 수는 같고 세 번 이내다")
    void childCountDoesNotIncreaseDashboardQueryCount() {
        // given: 자녀가 한 명인 ACTIVE 학부모와 자녀가 15명인 ACTIVE 학부모
        AppUser singleChildParent = saveActiveParent("query.single", "한 자녀 학부모");
        Child singleChild = childRepository.saveAndFlush(
                Child.create(singleChildParent, "외동 학생")
        );
        AppUser manyChildrenParent = saveActiveParent("query.many", "다자녀 학부모");
        List<Child> manyChildren = IntStream.range(0, CHILD_COUNT)
                .mapToObj(index -> Child.create(
                        manyChildrenParent,
                        "학생 " + String.format("%02d", index)
                ))
                .toList();
        childRepository.saveAllAndFlush(manyChildren);
        Statistics statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
        statistics.clear();

        // when: 한 자녀 대시보드와 15명 중 첫 자녀 대시보드를 각각 조회
        ParentChildDashboard singleChildDashboard = dashboardService.findDashboard(
                singleChildParent.getId(),
                singleChild.getId()
        );
        long singleChildStatements = statistics.getPrepareStatementCount();
        statistics.clear();
        ParentChildDashboard manyChildrenDashboard = dashboardService.findDashboard(
                manyChildrenParent.getId(),
                manyChildren.getFirst().getId()
        );
        long manyChildrenStatements = statistics.getPrepareStatementCount();

        // then: 반환 자녀 수와 무관하게 쿼리 수가 같고 현재 상한인 세 번을 넘지 않음
        assertThat(singleChildDashboard.selectableChildren()).hasSize(1);
        assertThat(manyChildrenDashboard.selectableChildren()).hasSize(CHILD_COUNT);
        assertThat(manyChildrenDashboard.selectedChildName()).isEqualTo("학생 00");
        assertThat(singleChildStatements)
                .isPositive()
                .isLessThanOrEqualTo(MAX_DASHBOARD_QUERY_COUNT);
        assertThat(manyChildrenStatements)
                .isEqualTo(singleChildStatements);
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }
}
