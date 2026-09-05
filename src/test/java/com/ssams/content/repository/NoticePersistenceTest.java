package com.ssams.content.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.global.config.JpaAuditingConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static com.ssams.content.domain.Notice.Audience.ALL;
import static com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        JpaAuditingConfig.class,
        NoticePersistenceTest.FixedClockConfiguration.class
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class NoticePersistenceTest {

    private static final Instant AUDIT_TIME =
            Instant.parse("2026-09-04T02:03:04.123456Z");
    private static final LocalDateTime AUDIT_TIME_UTC =
            LocalDateTime.ofInstant(AUDIT_TIME, ZoneOffset.UTC);

    @Autowired
    NoticeRepository noticeRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManager entityManager;

    @Test
    void noticeContentAudienceTargetsAndUtcAuditRoundTrip() {
        // given: 앞뒤 공백이 있는 제목, 줄바꿈 본문과 한 명의 선택 대상 자녀
        Child child = saveChild("선택 대상", ChildStatus.ACTIVE);
        String body = "첫 줄\n  들여쓴 둘째 줄";
        Notice stored = noticeRepository.saveAndFlush(Notice.publish(
                "  수영장 이용 안내  ",
                body,
                SELECTED_CHILDREN,
                List.of(child.getId())
        ));

        // when: 영속성 컨텍스트를 비우고 공지와 대상 관계를 다시 조회
        entityManager.clear();
        Notice reloaded = noticeRepository.findByIdWithTargets(stored.getId())
                .orElseThrow();

        // then: 정규화 제목·원문 줄바꿈·대상과 UTC 감사시각이 변형 없이 유지
        assertThat(reloaded.getTitle()).isEqualTo("수영장 이용 안내");
        assertThat(reloaded.getBody()).isEqualTo(body);
        assertThat(reloaded.getAudience()).isEqualTo(SELECTED_CHILDREN);
        assertThat(reloaded.getTargetChildIds()).containsExactly(child.getId());
        assertThat(reloaded.getVersion()).isZero();
        assertThat(reloaded.getCreatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(reloaded.getUpdatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT created_at
                FROM notice
                WHERE id = ?
                """, LocalDateTime.class, stored.getId())).isEqualTo(AUDIT_TIME_UTC);
    }

    @Test
    void blankBodyBecomesNullWhileNonBlankWhitespaceIsPreserved() {
        // given: 공백뿐인 선택 본문과 의미 있는 앞뒤 공백·줄바꿈을 가진 본문
        Notice blank = Notice.publish("본문 없음", " \n\t ", ALL, List.of());
        String formattedBody = "  준비물\n수건  ";
        Notice formatted = Notice.publish("본문 있음", formattedBody, ALL, List.of());

        // when: 두 공지를 저장한 뒤 실제 엔티티 값을 다시 조회
        noticeRepository.saveAllAndFlush(List.of(blank, formatted));
        entityManager.clear();
        Notice reloadedBlank = noticeRepository.findById(blank.getId()).orElseThrow();
        Notice reloadedFormatted = noticeRepository.findById(formatted.getId()).orElseThrow();

        // then: 공백뿐인 본문만 NULL이고 의미 있는 본문의 서식 문자는 보존
        assertThat(reloadedBlank.getBody()).isNull();
        assertThat(reloadedFormatted.getBody()).isEqualTo(formattedBody);
    }

    @Test
    void domainRejectsInvalidContentAudienceAndTargetCombinations() {
        // given: 필수 제목·본문 길이·공개 범위·대상 관계의 각 경계를 벗어난 값

        // when: 잘못된 조합으로 공지 도메인을 생성
        // then: 저장 전에 모든 잘못된 값과 조용한 대상 중복 제거를 거부
        assertThatThrownBy(() -> Notice.publish(null, null, ALL, List.of()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Notice.publish("   ", null, ALL, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish("가".repeat(101), null, ALL, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish("제목", "가".repeat(10_001), ALL, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish("제목", null, null, List.of()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Notice.publish("제목", null, ALL, List.of(1L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish(
                "제목", null, SELECTED_CHILDREN, List.of()
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish(
                "제목", null, SELECTED_CHILDREN, List.of(1L, 1L)
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Notice.publish(
                "제목", null, SELECTED_CHILDREN, List.of(0L)
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void contentAndTargetOnlyChangesEachAdvanceAggregateVersion() {
        // given: 첫 번째 자녀만 선택한 버전 0 공지와 교체할 두 번째 자녀
        Child first = saveChild("첫 대상", ChildStatus.ACTIVE);
        Child second = saveChild("둘째 대상", ChildStatus.ACTIVE);
        Notice notice = noticeRepository.saveAndFlush(Notice.publish(
                "첫 제목", null, SELECTED_CHILDREN, List.of(first.getId())
        ));

        // when: 내용만 한 번 수정한 뒤 대상 컬렉션만 다시 변경
        notice.revise(
                "바뀐 제목", "바뀐 본문", SELECTED_CHILDREN, List.of(first.getId())
        );
        noticeRepository.flush();
        assertThat(notice.getVersion()).isEqualTo(1);
        notice.revise(
                "바뀐 제목", "바뀐 본문", SELECTED_CHILDREN, List.of(second.getId())
        );
        noticeRepository.flush();
        entityManager.clear();
        Notice reloaded = noticeRepository.findByIdWithTargets(notice.getId())
                .orElseThrow();

        // then: 스칼라와 대상만의 변경 모두 공지 aggregate 버전을 올려 동시 덮어쓰기를 방지
        assertThat(reloaded.getVersion()).isEqualTo(2);
        assertThat(reloaded.getTargetChildIds()).containsExactly(second.getId());
    }

    @Test
    void databaseRejectsInvalidNoticeScalarValues() {
        // given: DB 검증을 우회해 넣을 미지원 공개 범위와 잘못된 제목·본문·버전

        // when: 각 CHECK 제약을 위반하는 공지를 SQL로 직접 저장
        // then: MySQL이 애플리케이션 검증 밖의 잘못된 공지 행도 모두 거부
        assertThatThrownBy(() -> insertNotice(
                7_001L, 0L, " GROUP ", null, "ALL"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_notice_title");
        assertThatThrownBy(() -> insertNotice(
                7_002L, 0L, "제목", "가".repeat(10_001), "ALL"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_notice_body");
        assertThatThrownBy(() -> insertNotice(
                7_003L, 0L, "제목", null, "GROUP"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_notice_audience");
        assertThatThrownBy(() -> insertNotice(
                7_004L, -1L, "제목", null, "ALL"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_notice_version");
    }

    @Test
    void targetPrimaryKeyAndForeignKeysRejectInvalidRelations() {
        // given: 선택 공개 공지와 정상 대상 자녀 한 명
        Child child = saveChild("관계 대상", ChildStatus.ACTIVE);
        Notice notice = noticeRepository.saveAndFlush(Notice.publish(
                "선택 공지", null, SELECTED_CHILDREN, List.of(child.getId())
        ));

        // when: 중복 대상, 미존재 공지와 미존재 자녀 관계를 SQL로 각각 저장
        // then: 복합 PK와 두 FK가 중복·고아 대상 관계를 모두 거부
        assertThatThrownBy(() -> insertTarget(notice.getId(), child.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertTarget(Long.MAX_VALUE, child.getId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_notice_target_notice");
        assertThatThrownBy(() -> insertTarget(notice.getId(), Long.MAX_VALUE))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_notice_target_child");
    }

    @Test
    void deletingNoticeCascadesTargetsButTargetedChildCannotBeDeleted() {
        // given: 서로 다른 선택 공지가 같은 자녀를 대상으로 참조하는 상태
        Child child = saveChild("삭제 경계 대상", ChildStatus.ACTIVE);
        Notice cascadeNotice = noticeRepository.saveAndFlush(Notice.publish(
                "삭제할 공지", null, SELECTED_CHILDREN, List.of(child.getId())
        ));
        Notice retainedNotice = noticeRepository.saveAndFlush(Notice.publish(
                "남길 공지", null, SELECTED_CHILDREN, List.of(child.getId())
        ));

        // when: 첫 공지를 직접 삭제하고 아직 참조되는 자녀 삭제도 시도
        jdbcTemplate.update("DELETE FROM notice WHERE id = ?", cascadeNotice.getId());

        // then: 첫 대상 행은 CASCADE되고 남은 대상 관계는 자녀 물리 삭제를 RESTRICT
        assertThat(targetCount(cascadeNotice.getId())).isZero();
        assertThat(targetCount(retainedNotice.getId())).isEqualTo(1L);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM child WHERE id = ?", child.getId()
        )).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_notice_target_child");
    }

    @Test
    void visibleQueriesUseOnlyAllOrCurrentChildTargetsWithStableOrdering() {
        // given: ALL 공지와 서로 다른 두 자녀만 대상으로 한 선택 공지 세 건
        Child first = saveChild("첫 조회 자녀", ChildStatus.ACTIVE);
        Child second = saveChild("둘째 조회 자녀", ChildStatus.ACTIVE);
        Notice all = noticeRepository.saveAndFlush(Notice.publish(
                "전체 공지", null, ALL, List.of()
        ));
        Notice firstOnly = noticeRepository.saveAndFlush(Notice.publish(
                "첫 자녀 공지", null, SELECTED_CHILDREN, List.of(first.getId())
        ));
        Notice secondOnly = noticeRepository.saveAndFlush(Notice.publish(
                "둘째 자녀 공지", null, SELECTED_CHILDREN, List.of(second.getId())
        ));
        PageRequest latestFirst = PageRequest.of(
                0,
                10,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        );

        // when: 첫 자녀의 목록·상세와 공지 뒤 등록한 새 자녀의 목록을 조회
        Page<Notice> firstPage = noticeRepository.findVisibleToChild(
                first.getId(), latestFirst
        );
        boolean firstCanOpenOwn = noticeRepository.findVisibleById(
                firstOnly.getId(), first.getId()
        ).isPresent();
        boolean firstCanOpenSecond = noticeRepository.findVisibleById(
                secondOnly.getId(), first.getId()
        ).isPresent();
        Child laterChild = saveChild("나중 등록 자녀", ChildStatus.INACTIVE);
        Page<Notice> laterPage = noticeRepository.findVisibleToChild(
                laterChild.getId(), latestFirst
        );

        // then: ALL과 현재 자녀 대상만 보이며 동률은 ID 역순이고 미래 자녀도 과거 ALL을 조회
        assertThat(firstPage.getContent())
                .extracting(Notice::getId)
                .containsExactly(firstOnly.getId(), all.getId());
        assertThat(firstCanOpenOwn).isTrue();
        assertThat(firstCanOpenSecond).isFalse();
        assertThat(laterPage.getContent())
                .extracting(Notice::getId)
                .containsExactly(all.getId());
    }

    @Test
    void targetCountsAreAggregatedForAllRequestedNotices() {
        // given: 대상이 없는 ALL 공지와 각각 한 명·두 명 대상인 선택 공지
        Child first = saveChild("집계 첫 대상", ChildStatus.ACTIVE);
        Child second = saveChild("집계 둘째 대상", ChildStatus.ACTIVE);
        Notice all = noticeRepository.saveAndFlush(Notice.publish(
                "전체", null, ALL, List.of()
        ));
        Notice one = noticeRepository.saveAndFlush(Notice.publish(
                "한 명", null, SELECTED_CHILDREN, List.of(first.getId())
        ));
        Notice two = noticeRepository.saveAndFlush(Notice.publish(
                "두 명", null, SELECTED_CHILDREN, List.of(first.getId(), second.getId())
        ));

        // when: 관리자 한 페이지의 공지 ID를 한 번에 전달해 대상 수를 집계
        List<NoticeRepository.TargetCount> counts =
                noticeRepository.countTargetsByNoticeIds(List.of(
                        all.getId(), one.getId(), two.getId()
                ));

        // then: 공지별 추가 조회 없이 0명·1명·2명 대상 수를 모두 반환
        assertThat(counts)
                .extracting(
                        NoticeRepository.TargetCount::getNoticeId,
                        NoticeRepository.TargetCount::getTargetCount
                )
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(all.getId(), 0L),
                        org.assertj.core.groups.Tuple.tuple(one.getId(), 1L),
                        org.assertj.core.groups.Tuple.tuple(two.getId(), 2L)
                );
    }

    private Child saveChild(String name, ChildStatus status) {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private void insertNotice(
            long id,
            long version,
            String title,
            String body,
            String audience
    ) {
        jdbcTemplate.update("""
                INSERT INTO notice (
                    id, version, title, body, audience, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, version, title, body, audience, AUDIT_TIME_UTC, AUDIT_TIME_UTC);
    }

    private void insertTarget(long noticeId, long childId) {
        jdbcTemplate.update("""
                INSERT INTO notice_target_child (notice_id, child_id)
                VALUES (?, ?)
                """, noticeId, childId);
    }

    private long targetCount(long noticeId) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM notice_target_child
                WHERE notice_id = ?
                """, Long.class, noticeId);
    }

    @TestConfiguration
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(AUDIT_TIME, ZoneOffset.UTC);
        }
    }
}
