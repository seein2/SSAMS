package com.ssams.analytics.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "ssams.schedule.official-holiday.service-key=")
@Import({TestcontainersConfiguration.class, PageViewServiceIntegrationTest.FixedClockConfiguration.class})
class PageViewServiceIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 2, 15, 0, 123_456_000);

    @Autowired PageViewService service;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @Test
    void firstViewStartsAtOneForEachAccount() {
        // given: 다른 계정에는 방문 기록이 있고 새 계정에는 조회 기록이 없음
        recordPastView(createParent("existing-parent"), 3, NOW.minusMinutes(1));
        long userId = createParent("first-visit-parent");

        // when: 새 계정이 홈을 엶
        service.recordPageView(userId, "parent_home");

        // then: 새 계정의 첫 방문 번호와 UTC 조회 시각을 저장함
        assertThat(visitNumbers(userId)).containsExactly(1L);
        assertThat(jdbc.queryForObject("""
                SELECT viewed_at FROM page_view WHERE user_id = ?
                """, LocalDateTime.class, userId)).isEqualTo(NOW);
    }

    @Test
    void reusesVisitNumberWhenLastViewWasLessThanThirtyMinutesAgo() {
        // given: 같은 방문의 첫 조회는 한 시간 전이고 마지막 조회는 30분 이내임
        long userId = createParent("returning-parent");
        recordPastView(userId, 4, NOW.minusMinutes(60));
        recordPastView(userId, 4, NOW.minusMinutes(30).plusNanos(1_000));

        // when: 같은 계정이 기록 화면을 엶
        service.recordPageView(userId, "parent_records");

        // then: 마지막 조회를 기준으로 방문 번호 4를 이어 씀
        assertThat(visitNumbers(userId)).containsExactly(4L, 4L, 4L);
    }

    @Test
    void startsNextVisitAtExactlyThirtyMinutesOfInactivity() {
        // given: 방문 번호 7의 마지막 조회가 정확히 30분 전임
        long userId = createParent("inactive-parent");
        recordPastView(userId, 7, NOW.minusMinutes(30));

        // when: 같은 계정이 일정 화면을 엶
        service.recordPageView(userId, "parent_schedule");

        // then: 기존 기록을 보존하고 새 조회에 다음 방문 번호를 붙임
        assertThat(visitNumbers(userId)).containsExactly(7L, 8L);
    }

    @Test
    void concurrentViewsForSameAccountShareOneNewVisit() throws Exception {
        // given: 같은 계정의 마지막 조회가 30분 넘게 지났고 두 요청을 동시에 시작할 수 있음
        long userId = createParent("concurrent-parent");
        recordPastView(userId, 5, NOW.minusMinutes(31));
        CyclicBarrier start = new CyclicBarrier(2);

        // when: 같은 계정으로 홈과 기록 화면의 조회를 동시에 저장함
        try (var executor = Executors.newFixedThreadPool(2)) {
            var home = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                service.recordPageView(userId, "parent_home");
                return null;
            });
            var records = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                service.recordPageView(userId, "parent_records");
                return null;
            });
            home.get(10, TimeUnit.SECONDS);
            records.get(10, TimeUnit.SECONDS);
        }

        // then: 두 화면 조회가 서로 다른 행으로 저장되고 새 방문 번호를 공유함
        assertThat(visitNumbers(userId)).containsExactly(5L, 6L, 6L);
        assertThat(jdbc.queryForList("""
                SELECT screen_code FROM page_view WHERE user_id = ? AND visit_no = 6
                """, String.class, userId)).containsExactlyInAnyOrder("parent_home", "parent_records");
    }

    private long createParent(String loginId) {
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation(loginId, "{noop}password");
        return users.save(parent).getId();
    }

    private void recordPastView(long userId, long visitNo, LocalDateTime viewedAt) {
        jdbc.update("""
                INSERT INTO page_view (user_id, visit_no, screen_code, viewed_at)
                VALUES (?, ?, 'parent_home', ?)
                """, userId, visitNo, viewedAt);
    }

    private List<Long> visitNumbers(long userId) {
        return jdbc.queryForList("""
                SELECT visit_no FROM page_view WHERE user_id = ? ORDER BY id
                """, Long.class, userId);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock pageViewClock() {
            return Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        }
    }
}
