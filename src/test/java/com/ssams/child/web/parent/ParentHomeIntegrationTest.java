package com.ssams.child.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeCommand;
import com.ssams.content.application.ParentNoticeService.LatestNotice;
import com.ssams.content.domain.Notice;
import com.ssams.content.domain.NoticeImage;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.schedule.application.ParentScheduleCalendarService.NextSchedule;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.ScheduleEventRepository;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import com.ssams.swim.web.SwimRecordGraph;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({TestcontainersConfiguration.class, ParentHomeIntegrationTest.FixedClockConfiguration.class})
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학부모 홈 세 카드의 실제 조회·공개 범위·쿼리 회귀 테스트")
class ParentHomeIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-09-06T15:30:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 7);
    private static final long MAX_HOME_QUERY_COUNT = 20;

    @TempDir
    static Path imageDirectory;

    @DynamicPropertySource
    static void privateImageDirectory(DynamicPropertyRegistry registry) {
        registry.add("ssams.notice.images.directory", () -> imageDirectory.toString());
    }

    @Autowired MockMvc mockMvc;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired SwimRecordRepository records;
    @Autowired ScheduleEventRepository events;
    @Autowired NoticeRepository notices;
    @Autowired AdminNoticeService noticeManagement;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;

    private AppUser admin;
    private AppUser parent;
    private AppUser otherParent;
    private Child selected;
    private Child sibling;
    private Child unrelated;

    @BeforeEach
    void cleanAndCreateFamilies() {
        jdbc.update("DELETE FROM notice");
        jdbc.update("DELETE FROM notice_image_deletion");
        jdbc.update("DELETE FROM schedule_event_target");
        jdbc.update("DELETE FROM schedule_event");
        jdbc.update("DELETE FROM swim_record");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("home-admin", "{noop}password", "홈 관리자"));
        parent = saveParent("home-parent", "홈 학부모");
        otherParent = saveParent("other-home-parent", "다른 집 학부모");
        selected = saveChild(parent, "선택 자녀");
        sibling = saveChild(parent, "형제 자녀");
        unrelated = saveChild(otherParent, "다른 집 자녀");
    }

    @Test
    void homeCombinesOnlyTheSelectedChildScheduleGraphAndLatestNoticeWithoutPhotoContent() throws Exception {
        // given: 선택 자녀의 일정·배영 100m 기록·사진 공지와 더 최근의 형제·타인 전용 데이터
        saveEvent(selected, "선택 자녀의 다음 일정", 2);
        saveEvent(sibling, "형제만 참석하는 이른 일정", 1);
        saveRecord(selected, TODAY.minusMonths(3), SwimStroke.BACKSTROKE, 100, 64_250);
        saveRecord(selected, TODAY, SwimStroke.BACKSTROKE, 100, 63_120);
        saveRecord(selected, TODAY.minusMonths(3).minusDays(1), SwimStroke.BACKSTROKE, 100, 80_000);
        saveRecord(selected, TODAY, FREESTYLE, 50, 11_110);
        saveRecord(sibling, TODAY, SwimStroke.BACKSTROKE, 100, 22_220);
        saveNotice("이전 전체 공지", null, 0);
        Notice visible = saveNotice("선택 자녀 최신 사진 공지", selected, 2);
        saveNotice("형제에게만 보이는 최신 공지", sibling, 1);
        saveNotice("다른 집 비공개 공지", unrelated, 1);

        // when: 학부모가 배영 100m 조건으로 선택 자녀의 홈을 실제 서비스와 DB에서 조회
        MvcResult result = home(selected, SwimStroke.BACKSTROKE, 100);
        String html = result.getResponse().getContentAsString();
        LatestNotice latest = latestNotice(result);

        // then: 세 카드가 같은 자녀를 가리키고 사진은 개수만 표시하며 본문·파일·타대상 내용은 노출하지 않음
        assertThat(nextSchedule(result).entry().title()).isEqualTo("선택 자녀의 다음 일정");
        assertThat(graph(result).points()).extracting(SwimRecordGraph.Point::time)
                .containsExactly("1:04.25", "1:03.12");
        assertThat(latest.id()).isEqualTo(visible.getId());
        assertThat(latest.createdAt()).isEqualTo(NOW);
        assertThat(latest.imageCount()).isEqualTo(2);
        assertThat(html).contains("선택 자녀의 다음 일정", "선택 자녀 최신 사진 공지", "사진 2장",
                        "2026-09-07 00:30", "1:04.25", "1:03.12",
                        "/parent/children/" + selected.getId() + "/notices/" + visible.getId(),
                        "/records?tab=main&amp;stroke=BACKSTROKE&amp;distanceM=100&amp;page=0")
                .doesNotContain("형제만 참석하는 이른 일정", "형제에게만 보이는 최신 공지",
                        "다른 집 비공개 공지", "이전 전체 공지", "상세에서만 공개할 본문",
                        "/notice-images/", "0:11.11", "0:22.22", "1:20.00",
                        "전체 기록 이력", "인터벌 기록");
        assertThat(html.indexOf("선택 자녀의 다음 일정")).isLessThan(html.indexOf("dashboard-record-card"));
        assertThat(html.indexOf("dashboard-record-card")).isLessThan(html.indexOf("선택 자녀 최신 사진 공지"));
    }

    @ParameterizedTest
    @CsvSource({"39200, 0.80초 단축", "40800, 0.80초 증가", "40000, 이전 기록과 동일"})
    void latestRecordSummaryComparesWithThePreviousMeasurement(int elapsedMs, String comparison) throws Exception {
        // given: 자유형 50m에서 날짜가 다른 두 기록
        saveRecord(selected, TODAY.minusDays(1), FREESTYLE, 50, 40_000);
        saveRecord(selected, TODAY, FREESTYLE, 50, elapsedMs);

        // when: 학부모가 자유형 50m 기록 카드를 확인
        String html = home(selected, FREESTYLE, 50).getResponse().getContentAsString();

        // then: 카드 상단에 측정일과 직전 기록 대비 변화가 표시됨
        assertThat(html).contains("dashboard-record-time", "dashboard-record-date", comparison);
        assertThat(html.indexOf("dashboard-record-summary")).isLessThan(html.indexOf("dashboard-record-filters"));
    }

    @Test
    void singleRecordSummaryShowsTimeAndDateWithoutAComparison() throws Exception {
        // given: 선택 종목의 최근 기록이 한 건뿐임
        saveRecord(selected, TODAY, FREESTYLE, 50, 32_400);

        // when: 학부모가 기록 카드를 확인
        String html = home(selected, FREESTYLE, 50).getResponse().getContentAsString();

        // then: 기록과 측정일을 표시하고 비교 결과는 표시하지 않음
        assertThat(html).contains("class=\"dashboard-record-time\">0:32.40", "class=\"dashboard-record-date\"")
                .doesNotContain("dashboard-record-difference");
    }

    @Test
    void latestNoticeBadgeDisappearsFromHomeAfterReading() throws Exception {
        // given: 학부모가 아직 열지 않은 최근 공지
        Notice notice = saveNotice("아직 읽지 않은 공지", selected, 0);
        String before = home(selected, FREESTYLE, 50).getResponse().getContentAsString();

        // when: 홈에서 연결되는 공지 상세를 열고 다시 홈을 확인
        mockMvc.perform(get("/parent/children/{childId}/notices/{noticeId}", selected.getId(), notice.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk());
        String after = home(selected, FREESTYLE, 50).getResponse().getContentAsString();

        // then: 최근 공지는 계속 표시하고 새 공지 표시만 사라짐
        assertThat(before).contains("notice-new-badge");
        assertThat(after).contains("아직 읽지 않은 공지").doesNotContain("notice-new-badge");
    }

    @Test
    void deletingLatestNoticesUpdatesTheHomeThenShowsAnExplicitEmptyNoticeCard() throws Exception {
        // given: 전체 공지와 그보다 최근인 선택 자녀 전용 공지가 홈에 표시되는 상태
        Notice older = saveNotice("남아 있는 전체 공지", null, 0);
        Notice latest = saveNotice("삭제할 최신 공지", selected, 0);
        assertThat(latestNotice(home(selected, FREESTYLE, 50)).id()).isEqualTo(latest.getId());

        // when: 최신 공지를 영구 삭제해 재조회한 뒤 남은 전체 공지도 삭제하고 다시 조회
        noticeManagement.delete(admin.getId(), latest.getId(), latest.getVersion());
        MvcResult afterFirstDeletion = home(selected, FREESTYLE, 50);
        noticeManagement.delete(admin.getId(), older.getId(), older.getVersion());
        MvcResult empty = home(selected, FREESTYLE, 50);

        // then: 이전 공지로 즉시 교체되며 마지막 삭제 후에는 오래된 제목 없이 공지 없음과 목록 링크를 표시
        assertThat(latestNotice(afterFirstDeletion).id()).isEqualTo(older.getId());
        assertThat(afterFirstDeletion.getResponse().getContentAsString())
                .contains("남아 있는 전체 공지").doesNotContain("삭제할 최신 공지");
        assertThat(latestNotice(empty)).isNull();
        assertThat(empty.getResponse().getContentAsString())
                .contains("공지사항 없음", "/parent/children/" + selected.getId() + "/notices")
                .doesNotContain("삭제할 최신 공지", "남아 있는 전체 공지", "/notice-images/");
    }

    @Test
    void audienceChangeImmediatelyRecalculatesTheLatestNoticeForEachChild() throws Exception {
        // given: 전체 공지 뒤에 선택 자녀에게만 공개된 최신 공지가 있는 상태
        Notice fallback = saveNotice("공통으로 볼 수 있는 공지", null, 0);
        Notice changed = saveNotice("공개 대상이 바뀌는 공지", selected, 0);
        assertThat(latestNotice(home(selected, FREESTYLE, 50)).id()).isEqualTo(changed.getId());

        // when: 관리자가 기존 선택 자녀를 제거하고 형제를 새 공개 대상으로 확정한 후 두 홈을 재조회
        noticeManagement.update(admin.getId(), changed.getId(), changed.getVersion(), new NoticeCommand(
                changed.getTitle(), changed.getBody(), Notice.Audience.SELECTED_CHILDREN,
                List.of(sibling.getId()), true));
        MvcResult selectedHome = home(selected, FREESTYLE, 50);
        MvcResult siblingHome = home(sibling, FREESTYLE, 50);

        // then: 기존 대상은 전체 공지만 보고 새 대상은 변경된 최신 공지를 보며 홈에 과거 공개 결과가 남지 않음
        assertThat(latestNotice(selectedHome).id()).isEqualTo(fallback.getId());
        assertThat(selectedHome.getResponse().getContentAsString())
                .contains("공통으로 볼 수 있는 공지").doesNotContain("공개 대상이 바뀌는 공지");
        assertThat(latestNotice(siblingHome).id()).isEqualTo(changed.getId());
        assertThat(siblingHome.getResponse().getContentAsString()).contains("공개 대상이 바뀌는 공지");
    }

    @Test
    void latestNoticeUsesPublishedTimeEvenWhenAnOlderNoticeHasALargerIdAndWasJustEdited() throws Exception {
        // given: 작은 ID의 공지는 하루 전 게시되었고 큰 ID의 공지는 이틀 전 게시되어 ID와 게시순이 반대인 상태
        Notice newer = saveNotice("게시 시각이 최신인 공지", selected, 0);
        Notice older = saveNotice("과거에 게시한 공지", selected, 0);
        Instant newerPublishedAt = NOW.minus(1, ChronoUnit.DAYS);
        Instant olderPublishedAt = NOW.minus(2, ChronoUnit.DAYS);
        jdbc.update("UPDATE notice SET created_at = ?, updated_at = ? WHERE id = ?",
                newerPublishedAt.atOffset(ZoneOffset.UTC).toLocalDateTime(),
                newerPublishedAt.atOffset(ZoneOffset.UTC).toLocalDateTime(), newer.getId());
        jdbc.update("UPDATE notice SET created_at = ?, updated_at = ? WHERE id = ?",
                olderPublishedAt.atOffset(ZoneOffset.UTC).toLocalDateTime(),
                olderPublishedAt.atOffset(ZoneOffset.UTC).toLocalDateTime(), older.getId());

        // when: 관리자가 과거 공지를 지금 수정하여 수정 시각도 게시순과 반대가 된 후 홈을 조회
        noticeManagement.update(admin.getId(), older.getId(), older.getVersion(), new NoticeCommand(
                "방금 수정한 과거 공지", older.getBody(), Notice.Audience.SELECTED_CHILDREN,
                List.of(selected.getId()), false));
        MvcResult result = home(selected, FREESTYLE, 50);

        // then: ID나 최근 수정 시각 대신 최초 게시 시각이 가장 새로운 공지를 계속 선택
        assertThat(newer.getId()).isLessThan(older.getId());
        assertThat(notices.findById(older.getId()).orElseThrow().getUpdatedAt()).isEqualTo(NOW);
        assertThat(latestNotice(result).id()).isEqualTo(newer.getId());
        assertThat(latestNotice(result).createdAt()).isEqualTo(newerPublishedAt);
        assertThat(result.getResponse().getContentAsString())
                .contains("게시 시각이 최신인 공지").doesNotContain("방금 수정한 과거 공지");
    }

    @Test
    void growingAllHomeDataKeepsQueryCountBoundedAndNeverLoadsNoticeImageCollections() throws Exception {
        // given: 세 카드가 모두 채워진 선택 자녀와 사진 첨부 공지 한 건, 형제·다른 집 자녀
        saveEvent(selected, "유지할 가장 가까운 일정", 2);
        saveRecord(selected, TODAY, FREESTYLE, 50, 40_120);
        saveNotice("처음 사진 공지", selected, 2);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        // when: 홈을 조회하고 자녀·다른 일정·기간 안팎 기록·사진 공지를 늘린 뒤 같은 조건으로 다시 조회
        MvcResult small = home(selected, FREESTYLE, 50);
        long smallQueryCount = statistics.getPrepareStatementCount();
        long smallImageLoads = statistics.getCollectionStatistics(Notice.class.getName() + ".images").getLoadCount();
        Notice latest = null;
        for (int index = 1; index <= 30; index++) {
            Child added = saveChild(index % 2 == 0 ? parent : otherParent, "추가 자녀 " + index);
            saveEvent(added, "다른 자녀의 일정 " + index, index + 3L);
            saveRecord(added, TODAY, FREESTYLE, 50, 20_000);
            saveRecord(selected, TODAY.minusDays(index), FREESTYLE, 50, 40_120 + index * 10);
            saveRecord(selected, TODAY.minusMonths(6).minusDays(index), FREESTYLE, 50, 30_000);
            latest = saveNotice("새 사진 공지 " + index, selected, 2);
            saveNotice("다른 자녀의 사진 공지 " + index, added, 2);
        }
        statistics.clear();
        MvcResult large = home(selected, FREESTYLE, 50);
        long largeQueryCount = statistics.getPrepareStatementCount();
        long largeImageLoads = statistics.getCollectionStatistics(Notice.class.getName() + ".images").getLoadCount();
        long loadedNotices = statistics.getEntityStatistics(Notice.class.getName()).getLoadCount();
        long loadedRecords = statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount();

        // then: 세 카드 조회 SQL 수는 고정이며 최신 공지 한 건·최근 기록만 읽고 사진 상세 collection은 읽지 않음
        assertThat(smallQueryCount).isPositive().isLessThanOrEqualTo(MAX_HOME_QUERY_COUNT);
        assertThat(largeQueryCount).isEqualTo(smallQueryCount).isLessThanOrEqualTo(MAX_HOME_QUERY_COUNT);
        assertThat(smallImageLoads).isZero();
        assertThat(largeImageLoads).isZero();
        assertThat(loadedNotices).isEqualTo(1);
        assertThat(loadedRecords).isEqualTo(31);
        assertThat(graph(small).points()).hasSize(1);
        assertThat(graph(large).points()).hasSize(31);
        assertThat(nextSchedule(large).entry().title()).isEqualTo("유지할 가장 가까운 일정");
        assertThat(latestNotice(large).id()).isEqualTo(latest.getId());
        assertThat(latestNotice(large).imageCount()).isEqualTo(2);
        assertThat(large.getResponse().getContentAsString())
                .contains("새 사진 공지 30", "사진 2장")
                .doesNotContain("상세에서만 공개할 본문", "/notice-images/",
                        "다른 자녀의 사진 공지", "전체 기록 이력", "인터벌 기록");
    }

    private MvcResult home(Child child, SwimStroke stroke, int distance) throws Exception {
        return mockMvc.perform(get("/parent/children/{childId}", child.getId())
                        .queryParam("stroke", stroke.name()).queryParam("distanceM", Integer.toString(distance))
                        .locale(Locale.KOREAN).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(view().name("child/parent/dashboard"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();
    }

    private static LatestNotice latestNotice(MvcResult result) {
        return (LatestNotice) result.getModelAndView().getModel().get("latestNotice");
    }

    private static SwimRecordGraph graph(MvcResult result) {
        return (SwimRecordGraph) result.getModelAndView().getModel().get("recordGraph");
    }

    private static NextSchedule nextSchedule(MvcResult result) {
        return (NextSchedule) result.getModelAndView().getModel().get("nextSchedule");
    }

    private Notice saveNotice(String title, Child target, int imageCount) {
        Notice notice = Notice.publish(title, "상세에서만 공개할 본문",
                target == null ? Notice.Audience.ALL : Notice.Audience.SELECTED_CHILDREN,
                target == null ? List.of() : List.of(target.getId()));
        notice.replaceImages(IntStream.range(0, imageCount).mapToObj(position -> NoticeImage.create(
                UUID.randomUUID() + ".png", "image/png", 100, 8, 6, position)).toList());
        return notices.saveAndFlush(notice);
    }

    private void saveEvent(Child target, String title, long hoursFromNow) {
        events.saveAndFlush(ScheduleEvent.create(title, ScheduleEvent.TargetScope.SELECTED,
                NOW.plus(hoursFromNow, ChronoUnit.HOURS), List.of(target.getId())));
    }

    private void saveRecord(Child child, LocalDate date, SwimStroke stroke, int distance, int elapsedMs) {
        records.saveAndFlush(SwimRecord.create(child.getId(), date, stroke, distance, elapsedMs, admin.getId()));
    }

    private AppUser saveParent(String login, String name) {
        AppUser user = AppUser.createInvitedParent(name, null, null);
        user.completeInvitation(login, "{noop}password");
        return users.saveAndFlush(user);
    }

    private Child saveChild(AppUser parent, String name) {
        return children.saveAndFlush(Child.create(parent, name));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock parentHomeClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
