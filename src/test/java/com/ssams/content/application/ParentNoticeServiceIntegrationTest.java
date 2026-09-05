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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ParentNoticeServiceIntegrationTest {

    @Autowired
    ParentNoticeService parentNoticeService;

    @Autowired
    AdminNoticeService adminNoticeService;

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
    void allNoticeIncludesChildrenRegisteredLaterAndInactiveContexts() {
        // given: 활성 관리자가 먼저 게시한 전체 공지와 활성 학부모
        AppUser admin = saveAdmin();
        AppUser parent = saveParent("전체 공지 학부모");
        adminNoticeService.create(admin.getId(), allCommand("전체 사진 공지"));

        // when: 공지 게시 후 자녀를 등록하고 그 자녀를 INACTIVE로 변경해 조회
        Child child = saveChild(parent, "나중 등록 자녀", ChildStatus.ACTIVE);
        child.changeBasicInformation(
                child.getName(),
                ChildStatus.INACTIVE,
                child.getSwimLevel()
        );
        childRepository.saveAndFlush(child);
        var page = parentNoticeService.findPage(parent.getId(), child.getId(), 0);

        // then: 대상 행이 없어도 이후 등록·비활성 자녀 컨텍스트에 전체 공지를 표시
        assertThat(page.notices().getContent())
                .extracting(ParentNoticeService.ParentSummary::title)
                .containsExactly("전체 사진 공지");
    }

    @Test
    void selectedNoticeDoesNotLeakToSiblingOrAnotherParent() {
        // given: 같은 학부모의 두 자녀 중 첫째만 대상으로 게시한 선택 공지와 다른 학부모 자녀
        AppUser admin = saveAdmin();
        AppUser parent = saveParent("형제 학부모");
        Child selected = saveChild(parent, "선택 자녀", ChildStatus.ACTIVE);
        Child sibling = saveChild(parent, "형제 자녀", ChildStatus.ACTIVE);
        AppUser otherParent = saveParent("다른 학부모");
        Child other = saveChild(otherParent, "다른 자녀", ChildStatus.ACTIVE);
        long noticeId = adminNoticeService.create(admin.getId(), new NoticeCommand(
                "개별 사진",
                "선택 자녀에게만 보여요",
                Notice.Audience.SELECTED_CHILDREN,
                List.of(selected.getId()),
                false
        ));

        // when: 선택 자녀·형제 자녀·다른 학부모 자녀 컨텍스트에서 목록과 상세를 조회
        // then: 선택 자녀만 조회하고 나머지 컨텍스트는 빈 목록과 같은 404 예외를 반환
        assertThat(parentNoticeService.findPage(parent.getId(), selected.getId(), 0)
                .notices().getContent())
                .extracting(ParentNoticeService.ParentSummary::id)
                .containsExactly(noticeId);
        assertThat(parentNoticeService.findPage(parent.getId(), sibling.getId(), 0)
                .notices()).isEmpty();
        assertThat(parentNoticeService.findPage(otherParent.getId(), other.getId(), 0)
                .notices()).isEmpty();
        assertThatThrownBy(() -> parentNoticeService.findDetail(
                parent.getId(),
                sibling.getId(),
                noticeId
        )).isInstanceOf(NoticeNotFoundException.class);
        assertThatThrownBy(() -> parentNoticeService.findDetail(
                otherParent.getId(),
                other.getId(),
                noticeId
        )).isInstanceOf(NoticeNotFoundException.class);
    }

    @Test
    void selectedTargetKeepsAccessAfterBecomingInactive() {
        // given: ACTIVE 자녀에게 선택 공지를 게시한 상태
        AppUser admin = saveAdmin();
        AppUser parent = saveParent("비활성 전환 학부모");
        Child child = saveChild(parent, "비활성 전환 자녀", ChildStatus.ACTIVE);
        long noticeId = adminNoticeService.create(admin.getId(), new NoticeCommand(
                "기존 선택 공지",
                null,
                Notice.Audience.SELECTED_CHILDREN,
                List.of(child.getId()),
                false
        ));

        // when: 공지 대상 자녀가 INACTIVE로 전환된 뒤 목록과 상세를 다시 조회
        child.changeBasicInformation(child.getName(), ChildStatus.INACTIVE, child.getSwimLevel());
        childRepository.saveAndFlush(child);
        var page = parentNoticeService.findPage(parent.getId(), child.getId(), 0);
        var detail = parentNoticeService.findDetail(parent.getId(), child.getId(), noticeId);

        // then: 기존 대상 관계를 유지하여 목록과 상세 접근을 모두 허용
        assertThat(page.notices().getContent())
                .extracting(ParentNoticeService.ParentSummary::id)
                .containsExactly(noticeId);
        assertThat(detail.notice().id()).isEqualTo(noticeId);
    }

    @Test
    void parentListUsesTenItemPagesAndLatestUsesTheSameOrder() {
        // given: 한 자녀에게 순서대로 게시한 전체 공지 11건
        AppUser admin = saveAdmin();
        AppUser parent = saveParent("페이지 학부모");
        Child child = saveChild(parent, "페이지 자녀", ChildStatus.ACTIVE);
        for (int index = 1; index <= 11; index++) {
            adminNoticeService.create(admin.getId(), allCommand("공지 " + index));
        }

        // when: 첫 페이지·두 번째 페이지와 최신 공지 한 건을 조회
        var first = parentNoticeService.findPage(parent.getId(), child.getId(), 0);
        var second = parentNoticeService.findPage(parent.getId(), child.getId(), 1);
        var latest = parentNoticeService.findLatest(parent.getId(), child.getId()).orElseThrow();

        // then: 페이지당 10건이며 최신 게시 공지부터 안정적으로 정렬하고 최신 조회도 일치
        assertThat(first.notices().getSize()).isEqualTo(10);
        assertThat(first.notices().getContent()).hasSize(10);
        assertThat(first.notices().getContent().getFirst().title()).isEqualTo("공지 11");
        assertThat(second.notices().getContent())
                .extracting(ParentNoticeService.ParentSummary::title)
                .containsExactly("공지 1");
        assertThat(latest.title()).isEqualTo("공지 11");
    }

    @Test
    void editingDoesNotChangePublishedOrderAndDeletionRemovesEveryReadPath() {
        // given: 먼저 게시한 공지와 나중에 게시한 공지를 볼 수 있는 자녀
        AppUser admin = saveAdmin();
        AppUser parent = saveParent("수정 삭제 학부모");
        Child child = saveChild(parent, "수정 삭제 자녀", ChildStatus.ACTIVE);
        long firstId = adminNoticeService.create(admin.getId(), allCommand("먼저 게시"));
        long latestId = adminNoticeService.create(admin.getId(), allCommand("나중 게시"));
        long firstVersion = noticeRepository.findById(firstId).orElseThrow().getVersion();

        // when: 먼저 게시한 공지를 수정하고 나중 공지를 영구 삭제
        adminNoticeService.update(
                admin.getId(),
                firstId,
                firstVersion,
                allCommand("먼저 게시 수정")
        );
        long latestVersion = noticeRepository.findById(latestId).orElseThrow().getVersion();
        adminNoticeService.delete(admin.getId(), latestId, latestVersion);
        var page = parentNoticeService.findPage(parent.getId(), child.getId(), 0);

        // then: 수정한 공지의 최초 게시 순서는 유지되고 삭제 공지는 목록·최신·상세에서 사라짐
        assertThat(page.notices().getContent())
                .extracting(ParentNoticeService.ParentSummary::title)
                .containsExactly("먼저 게시 수정");
        assertThat(parentNoticeService.findLatest(parent.getId(), child.getId()).orElseThrow().id())
                .isEqualTo(firstId);
        assertThatThrownBy(() -> parentNoticeService.findDetail(
                parent.getId(),
                child.getId(),
                latestId
        )).isInstanceOf(NoticeNotFoundException.class);
    }

    @Test
    void childOwnershipIsCheckedBeforeNoticeVisibility() {
        // given: 다른 학부모가 소유한 자녀와 전체 공지
        AppUser admin = saveAdmin();
        AppUser owner = saveParent("소유 학부모");
        AppUser attacker = saveParent("비소유 학부모");
        Child child = saveChild(owner, "소유 자녀", ChildStatus.ACTIVE);
        long noticeId = adminNoticeService.create(admin.getId(), allCommand("전체 공지"));

        // when: 비소유 학부모가 자녀 컨텍스트로 목록과 상세를 조회
        // then: 전체 공지 여부와 무관하게 자녀 소유권 경계에서 동일하게 찾을 수 없음 처리
        assertThatThrownBy(() -> parentNoticeService.findPage(
                attacker.getId(),
                child.getId(),
                0
        )).isInstanceOf(com.ssams.child.application.ChildDashboardNotFoundException.class);
        assertThatThrownBy(() -> parentNoticeService.findDetail(
                attacker.getId(),
                child.getId(),
                noticeId
        )).isInstanceOf(com.ssams.child.application.ChildDashboardNotFoundException.class);
    }

    private AppUser saveAdmin() {
        return userRepository.saveAndFlush(AppUser.createAdmin(
                unique("admin"),
                "{noop}password",
                "관리자"
        ));
    }

    private AppUser saveParent(String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(unique("parent"), "{noop}password");
        return userRepository.saveAndFlush(parent);
    }

    private Child saveChild(AppUser parent, String name, ChildStatus status) {
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private static NoticeCommand allCommand(String title) {
        return new NoticeCommand(
                title,
                null,
                Notice.Audience.ALL,
                List.of(),
                false
        );
    }

    private static String unique(String prefix) {
        return prefix + '-' + UUID.randomUUID();
    }
}
