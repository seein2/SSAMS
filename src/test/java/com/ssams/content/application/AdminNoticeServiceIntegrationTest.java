package com.ssams.content.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.UUID;

import static com.ssams.content.application.NoticeValidationException.Reason.EXPANSION_CONFIRMATION_REQUIRED;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_TARGETS;
import static com.ssams.content.application.NoticeValidationException.Reason.STALE_NOTICE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class AdminNoticeServiceIntegrationTest {

    @Autowired
    AdminNoticeService noticeService;

    @Autowired
    NoticeRepository noticeRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanNotices() {
        jdbcTemplate.update("DELETE FROM notice");
    }

    @Test
    void allNoticeNormalizesTitleAndBlankBodyWithoutTargetRows() {
        // given: 활성 관리자와 앞뒤 공백 제목·공백뿐인 선택 본문을 가진 전체 공지
        AppUser admin = saveAdmin();

        // when: 관리자가 전체 공지를 즉시 게시
        long noticeId = noticeService.create(admin.getId(), command(
                "  9월 휴관 안내  ",
                "  \n ",
                Notice.Audience.ALL,
                false
        ));

        // then: 제목은 정리하고 본문은 NULL이며 전체 공지 대상 행은 저장하지 않음
        Notice stored = noticeRepository.findByIdWithTargets(noticeId).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo("9월 휴관 안내");
        assertThat(stored.getBody()).isNull();
        assertThat(stored.getAudience()).isEqualTo(Notice.Audience.ALL);
        assertThat(stored.getTargetChildIds()).isEmpty();
    }

    @Test
    void selectedNoticeAcceptsMultipleActiveChildren() {
        // given: 활성 관리자와 서로 다른 두 ACTIVE 자녀
        AppUser admin = saveAdmin();
        Child first = saveChild("첫 대상", ChildStatus.ACTIVE);
        Child second = saveChild("둘째 대상", ChildStatus.ACTIVE);

        // when: 두 자녀를 선택해 일반 텍스트 본문 공지를 게시
        long noticeId = noticeService.create(admin.getId(), new NoticeCommand(
                "대회 사진",
                "첫 줄\n둘째 줄",
                Notice.Audience.SELECTED_CHILDREN,
                List.of(first.getId(), second.getId()),
                false
        ));

        // then: 본문 줄바꿈과 두 대상 관계를 그대로 저장
        Notice stored = noticeRepository.findByIdWithTargets(noticeId).orElseThrow();
        assertThat(stored.getBody()).isEqualTo("첫 줄\n둘째 줄");
        assertThat(stored.getTargetChildIds())
                .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    void invalidSelectedTargetRejectsTheWholeCreate() {
        // given: ACTIVE 자녀와 INACTIVE 자녀를 함께 선택한 공지 요청
        AppUser admin = saveAdmin();
        Child active = saveChild("활성 대상", ChildStatus.ACTIVE);
        Child inactive = saveChild("비활성 대상", ChildStatus.INACTIVE);

        // when: 신규 대상으로 허용되지 않는 INACTIVE 자녀를 섞어 게시
        // then: 대상 검증 예외를 반환하고 공지와 대상 행을 하나도 저장하지 않음
        assertReason(() -> noticeService.create(admin.getId(), new NoticeCommand(
                "잘못된 대상",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(active.getId(), inactive.getId()),
                false
        )), INVALID_TARGETS);
        assertThat(noticeRepository.count()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notice_target_child",
                Long.class
        )).isZero();
    }

    @Test
    void updateRequiresConfirmationForExpansionAndAllowsRemovingInactiveTarget() {
        // given: 두 선택 대상 중 한 명이 INACTIVE가 되고 새 ACTIVE 자녀가 생긴 공지
        AppUser admin = saveAdmin();
        Child retained = saveChild("유지 대상", ChildStatus.ACTIVE);
        Child removable = saveChild("제거 대상", ChildStatus.ACTIVE);
        Child added = saveChild("추가 대상", ChildStatus.ACTIVE);
        long noticeId = noticeService.create(admin.getId(), new NoticeCommand(
                "선택 공지",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(retained.getId(), removable.getId()),
                false
        ));
        setStatus(removable, ChildStatus.INACTIVE);
        long version = noticeRepository.findById(noticeId).orElseThrow().getVersion();
        NoticeCommand expanded = new NoticeCommand(
                "대상 변경",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(retained.getId(), added.getId()),
                false
        );

        // when: 비활성 기존 대상을 제거하고 새 ACTIVE 대상을 확인 없이 추가한 뒤 확인해 재시도
        assertReason(
                () -> noticeService.update(admin.getId(), noticeId, version, expanded),
                EXPANSION_CONFIRMATION_REQUIRED
        );
        noticeService.update(admin.getId(), noticeId, version, new NoticeCommand(
                expanded.title(),
                expanded.body(),
                expanded.audience(),
                expanded.targetChildIds(),
                true
        ));

        // then: 확인 전에는 변경하지 않고 확인 후 비활성 대상은 제거·새 대상은 추가
        Notice stored = noticeRepository.findByIdWithTargets(noticeId).orElseThrow();
        assertThat(stored.getTargetChildIds())
                .containsExactlyInAnyOrder(retained.getId(), added.getId());
        assertThat(stored.getTargetChildIds()).doesNotContain(removable.getId());
        assertThat(stored.getVersion()).isGreaterThan(version);
    }

    @Test
    void selectedToAllNeedsConfirmationAndRemovesTargetRows() {
        // given: ACTIVE 자녀 한 명에게만 공개된 선택 공지
        AppUser admin = saveAdmin();
        Child child = saveChild("기존 대상", ChildStatus.ACTIVE);
        long noticeId = noticeService.create(admin.getId(), new NoticeCommand(
                "선택 공지",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(child.getId()),
                false
        ));
        long version = noticeRepository.findById(noticeId).orElseThrow().getVersion();

        // when: 확인 없이 전체 공개로 넓힌 뒤 명시적으로 확인해 다시 저장
        assertReason(() -> noticeService.update(
                admin.getId(),
                noticeId,
                version,
                command("전체 전환", null, Notice.Audience.ALL, false)
        ), EXPANSION_CONFIRMATION_REQUIRED);
        noticeService.update(
                admin.getId(),
                noticeId,
                version,
                command("전체 전환", null, Notice.Audience.ALL, true)
        );

        // then: 공지는 전체 공개로 바뀌고 기존 선택 대상 행은 모두 제거
        Notice stored = noticeRepository.findByIdWithTargets(noticeId).orElseThrow();
        assertThat(stored.getAudience()).isEqualTo(Notice.Audience.ALL);
        assertThat(stored.getTargetChildIds()).isEmpty();
    }

    @Test
    void allToSelectedIsANarrowingChangeAndDoesNotNeedConfirmation() {
        // given: 모든 자녀에게 공개된 공지와 선택 대상으로 전환할 ACTIVE 자녀
        AppUser admin = saveAdmin();
        Child child = saveChild("선택할 대상", ChildStatus.ACTIVE);
        long noticeId = noticeService.create(admin.getId(), command(
                "전체 공지",
                null,
                Notice.Audience.ALL,
                false
        ));
        long version = noticeRepository.findById(noticeId).orElseThrow().getVersion();

        // when: 별도 확대 확인 없이 전체 공개를 한 자녀 선택 공개로 축소
        noticeService.update(admin.getId(), noticeId, version, new NoticeCommand(
                "선택 공지로 변경",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(child.getId()),
                false
        ));

        // then: 축소 변경을 허용하고 선택한 자녀만 대상 관계로 저장
        Notice stored = noticeRepository.findByIdWithTargets(noticeId).orElseThrow();
        assertThat(stored.getAudience()).isEqualTo(Notice.Audience.SELECTED_CHILDREN);
        assertThat(stored.getTargetChildIds()).containsExactly(child.getId());
    }

    @Test
    void staleUpdateIsRejectedAndDeletePhysicallyRemovesNotice() {
        // given: 활성 관리자가 게시한 전체 공지와 최초 버전
        AppUser admin = saveAdmin();
        long noticeId = noticeService.create(admin.getId(), command(
                "삭제할 공지",
                null,
                Notice.Audience.ALL,
                false
        ));
        long initialVersion = noticeRepository.findById(noticeId).orElseThrow().getVersion();
        noticeService.update(admin.getId(), noticeId, initialVersion, command(
                "먼저 수정된 공지",
                null,
                Notice.Audience.ALL,
                false
        ));

        // when: 오래된 버전으로 다시 수정한 뒤 최신 버전으로 영구 삭제
        assertReason(() -> noticeService.update(
                admin.getId(),
                noticeId,
                initialVersion,
                command("덮어쓸 공지", null, Notice.Audience.ALL, false)
        ), STALE_NOTICE);
        long latestVersion = noticeRepository.findById(noticeId).orElseThrow().getVersion();
        noticeService.delete(admin.getId(), noticeId, latestVersion);

        // then: 오래된 수정은 반영하지 않고 공지와 대상 관계를 복구 불가능하게 삭제
        assertThat(noticeRepository.findById(noticeId)).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notice_target_child WHERE notice_id = ?",
                Long.class,
                noticeId
        )).isZero();
    }

    @Test
    void currentDatabaseRoleAndStatusProtectEveryWriteUseCase() {
        // given: ACTIVE 관리자 외에 COACH와 현재 SUSPENDED인 관리자 계정
        AppUser admin = saveAdmin();
        AppUser coach = userRepository.save(AppUser.createCoach(
                unique("coach"),
                "{noop}password",
                "강사"
        ));
        AppUser suspendedAdmin = saveAdmin();
        suspendedAdmin.suspend();
        userRepository.saveAndFlush(suspendedAdmin);

        // when: COACH와 정지된 관리자가 Service를 직접 호출해 공지를 게시
        // then: 세션 권한과 무관하게 현재 DB 상태를 확인하여 두 요청을 모두 거부
        assertThatThrownBy(() -> noticeService.create(
                coach.getId(),
                command("강사 공지", null, Notice.Audience.ALL, false)
        )).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> noticeService.create(
                suspendedAdmin.getId(),
                command("정지 관리자 공지", null, Notice.Audience.ALL, false)
        )).isInstanceOf(AccessDeniedException.class);
        assertThat(noticeRepository.count()).isZero();
        assertThat(admin.getId()).isPositive();
    }

    private AppUser saveAdmin() {
        return userRepository.saveAndFlush(AppUser.createAdmin(
                unique("admin"),
                "{noop}password",
                "관리자"
        ));
    }

    private Child saveChild(String name, ChildStatus status) {
        AppUser parent = AppUser.createInvitedParent(name + " 학부모", null, null);
        parent.completeInvitation(unique("parent"), "{noop}password");
        userRepository.saveAndFlush(parent);
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private void setStatus(Child child, ChildStatus status) {
        child.changeBasicInformation(child.getName(), status, child.getSwimLevel());
        childRepository.saveAndFlush(child);
    }

    private static NoticeCommand command(
            String title,
            String body,
            Notice.Audience audience,
            boolean confirmed
    ) {
        return new NoticeCommand(title, body, audience, List.of(), confirmed);
    }

    private static void assertReason(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
            NoticeValidationException.Reason reason
    ) {
        assertThatThrownBy(action)
                .isInstanceOf(NoticeValidationException.class)
                .satisfies(exception -> assertThat(
                        ((NoticeValidationException) exception).getReason()
                ).isEqualTo(reason));
    }

    private static String unique(String prefix) {
        return prefix + '-' + UUID.randomUUID();
    }
}
