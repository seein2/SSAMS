package com.ssams.content.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.domain.NoticeImage;
import com.ssams.content.repository.NoticeRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("공지 조회 쿼리 수·조회량 통합 테스트")
class NoticeQueryCountIntegrationTest {

    private static final int PAGE_SIZE = 10;
    private static final long MAX_ADMIN_LIST_QUERY_COUNT = 3;
    private static final long MAX_PARENT_LIST_QUERY_COUNT = 5;
    private static final long MAX_LATEST_QUERY_COUNT = 5;

    @Autowired
    AdminNoticeService adminNoticeService;

    @Autowired
    ParentNoticeService parentNoticeService;

    @Autowired
    NoticeRepository noticeRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void cleanNotices() {
        jdbcTemplate.update("DELETE FROM notice");
    }

    @Test
    @DisplayName("관리자 목록은 10건을 채울 때 pagination count SQL만 한 번 허용하고 첫 페이지로 제한한다")
    void adminListGrowthAddsAtMostPaginationCountQueryAndKeepsPageBounded() {
        // given: 같은 자녀를 대상으로 하고 사진 두 장이 첨부된 선택 공지 한 건과 쿼리 통계
        AppUser parent = saveActiveParent("관리자 조회 대상 학부모");
        Child target = saveChild(parent, "관리자 조회 대상 자녀");
        saveSelectedNotice("공지 01", target.getId());
        Statistics statistics = statistics();
        statistics.clear();

        // when: 한 건 목록을 조회한 뒤 공지 열 건을 추가하여 첫 페이지를 다시 조회
        var single = adminNoticeService.findAll(0);
        long singleQueryCount = statistics.getPrepareStatementCount();
        IntStream.rangeClosed(2, 11)
                .forEach(index -> saveSelectedNotice(title(index), target.getId()));
        statistics.clear();
        var many = adminNoticeService.findAll(0);
        long manyQueryCount = statistics.getPrepareStatementCount();
        long loadedNotices = statistics()
                .getEntityStatistics(Notice.class.getName())
                .getLoadCount();

        // then: 대상과 사진 수를 N+1 없이 표시하고 count SQL만 최대 한 번 추가하여 최신 10건만 로딩
        assertThat(single.getContent()).hasSize(1);
        assertThat(single.getContent().getFirst().targetCount()).isEqualTo(1);
        assertThat(single.getContent().getFirst().imageCount()).isEqualTo(2);
        assertThat(many.getTotalElements()).isEqualTo(11);
        assertThat(many.getSize()).isEqualTo(PAGE_SIZE);
        assertThat(many.getContent()).hasSize(PAGE_SIZE);
        assertThat(many.getContent()).allSatisfy(summary -> {
            assertThat(summary.targetCount()).isEqualTo(1);
            assertThat(summary.imageCount()).isEqualTo(2);
        });
        assertThat(loadedNotices).isEqualTo(PAGE_SIZE);
        assertThat(statistics.getCollectionStatistics(Notice.class.getName() + ".images").getLoadCount()).isZero();
        assertBoundedPageQueryCount(
                singleQueryCount,
                manyQueryCount,
                MAX_ADMIN_LIST_QUERY_COUNT
        );
    }

    @Test
    @DisplayName("학부모 목록은 10건을 채울 때 pagination count SQL만 한 번 허용하고 첫 페이지로 제한한다")
    void parentListGrowthAddsAtMostPaginationCountQueryAndKeepsPageBounded() {
        // given: 한 자녀가 볼 수 있고 사진 두 장이 첨부된 전체 공지 한 건과 쿼리 통계
        AppUser parent = saveActiveParent("학부모 목록 조회자");
        Child child = saveChild(parent, "학부모 목록 조회 자녀");
        saveAllNotice("공지 01");
        Statistics statistics = statistics();
        statistics.clear();

        // when: 한 건 목록을 조회한 뒤 전체 공지 열 건을 추가하여 같은 자녀로 재조회
        var single = parentNoticeService.findPage(parent.getId(), child.getId(), 0);
        long singleQueryCount = statistics.getPrepareStatementCount();
        IntStream.rangeClosed(2, 11)
                .forEach(index -> saveAllNotice(title(index)));
        statistics.clear();
        var many = parentNoticeService.findPage(parent.getId(), child.getId(), 0);
        long manyQueryCount = statistics.getPrepareStatementCount();
        long loadedNotices = statistics()
                .getEntityStatistics(Notice.class.getName())
                .getLoadCount();

        // then: 사진을 로딩하지 않고 사진 수를 표시하며 소유권·페이지 조회 SQL 수는 고정 상한
        assertThat(single.notices().getContent()).hasSize(1);
        assertThat(single.notices().getContent().getFirst().imageCount()).isEqualTo(2);
        assertThat(many.notices().getTotalElements()).isEqualTo(11);
        assertThat(many.notices().getSize()).isEqualTo(PAGE_SIZE);
        assertThat(many.notices().getContent()).hasSize(PAGE_SIZE);
        assertThat(many.notices().getContent().getFirst().title()).isEqualTo("공지 11");
        assertThat(many.notices().getContent()).allSatisfy(summary ->
                assertThat(summary.imageCount()).isEqualTo(2));
        assertThat(loadedNotices).isEqualTo(PAGE_SIZE);
        assertThat(statistics.getCollectionStatistics(Notice.class.getName() + ".images").getLoadCount()).isZero();
        assertBoundedPageQueryCount(
                singleQueryCount,
                manyQueryCount,
                MAX_PARENT_LIST_QUERY_COUNT
        );
    }

    @Test
    @DisplayName("최신 공지는 전체 데이터가 1건에서 26건으로 늘어도 한 건만 같은 SQL 수로 읽는다")
    void latestNoticeGrowthKeepsQueryCountAndLoadedNoticeCountConstant() {
        // given: 한 자녀가 볼 수 있고 사진 두 장이 첨부된 전체 공지 한 건과 쿼리 통계
        AppUser parent = saveActiveParent("최신 공지 조회자");
        Child child = saveChild(parent, "최신 공지 조회 자녀");
        saveAllNotice("공지 01");
        Statistics statistics = statistics();
        statistics.clear();

        // when: 최신 공지를 조회한 뒤 전체 공지를 25건 더 게시하고 다시 조회
        var single = parentNoticeService.findLatest(parent.getId(), child.getId())
                .orElseThrow();
        long singleQueryCount = statistics.getPrepareStatementCount();
        long singleLoadedNotices = statistics
                .getEntityStatistics(Notice.class.getName())
                .getLoadCount();
        IntStream.rangeClosed(2, 26)
                .forEach(index -> saveAllNotice(title(index)));
        statistics.clear();
        var many = parentNoticeService.findLatest(parent.getId(), child.getId())
                .orElseThrow();
        long manyQueryCount = statistics.getPrepareStatementCount();
        long manyLoadedNotices = statistics
                .getEntityStatistics(Notice.class.getName())
                .getLoadCount();

        // then: 데이터 총량과 무관하게 가장 최근 공지 한 건과 사진 수만 조회하고 사진은 로딩하지 않음
        assertThat(single.title()).isEqualTo("공지 01");
        assertThat(single.imageCount()).isEqualTo(2);
        assertThat(many.title()).isEqualTo("공지 26");
        assertThat(many.imageCount()).isEqualTo(2);
        assertThat(singleLoadedNotices).isEqualTo(1);
        assertThat(manyLoadedNotices).isEqualTo(singleLoadedNotices);
        assertThat(singleQueryCount)
                .isPositive()
                .isLessThanOrEqualTo(MAX_LATEST_QUERY_COUNT);
        assertThat(manyQueryCount).isEqualTo(singleQueryCount);
        assertThat(statistics.getCollectionStatistics(Notice.class.getName() + ".images").getLoadCount()).isZero();
    }

    private void saveAllNotice(String title) {
        Notice notice = Notice.publish(
                title,
                null,
                Notice.Audience.ALL,
                List.of()
        );
        attachImageMetadata(notice);
        noticeRepository.saveAndFlush(notice);
    }

    private void saveSelectedNotice(String title, long childId) {
        Notice notice = Notice.publish(
                title,
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(childId)
        );
        attachImageMetadata(notice);
        noticeRepository.saveAndFlush(notice);
    }

    private void attachImageMetadata(Notice notice) {
        notice.replaceImages(IntStream.range(0, 2).mapToObj(position -> NoticeImage.create(
                UUID.randomUUID() + ".png", "image/png", 100, 8, 6, position
        )).toList());
    }

    private AppUser saveActiveParent(String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(unique("notice-query-parent"), "{noop}password");
        return userRepository.saveAndFlush(parent);
    }

    private Child saveChild(AppUser parent, String name) {
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                ChildStatus.ACTIVE,
                SwimLevel.UNASSESSED
        ));
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private static void assertBoundedPageQueryCount(
            long singleQueryCount,
            long manyQueryCount,
            long maximum
    ) {
        // Spring Data는 첫 페이지가 덜 차면 count를 생략하고 가득 차면 전체 건수용 count 한 번을 실행할 수 있다.
        assertThat(singleQueryCount).isPositive().isLessThanOrEqualTo(maximum);
        assertThat(manyQueryCount)
                .isBetween(singleQueryCount, singleQueryCount + 1)
                .isLessThanOrEqualTo(maximum);
    }

    private static String title(int index) {
        return "공지 " + String.format("%02d", index);
    }

    private static String unique(String prefix) {
        return prefix + '-' + UUID.randomUUID();
    }
}
