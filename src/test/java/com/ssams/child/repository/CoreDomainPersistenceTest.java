package com.ssams.child.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.global.config.JpaAuditingConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        JpaAuditingConfig.class
})
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class CoreDomainPersistenceTest {

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void oneParentCanOwnMultipleChildren() {
        // given: 학부모 한 명과 자녀 두 명
        AppUser parent = saveParent();

        childRepository.save(Child.create(parent, "첫째"));
        childRepository.save(Child.create(parent, "둘째"));

        entityManager.flush();
        entityManager.clear();

        // when: 학부모 ID로 자녀 조회
        List<Child> children =
                childRepository.findAllByParent_Id(parent.getId());

        // then: 두 자녀가 모두 저장
        assertThat(children)
                .extracting(Child::getName)
                .containsExactlyInAnyOrder("첫째", "둘째");
    }

    @Test
    void enumValuesAreStoredAsStrings() {
        // given: 기본 Enum 값을 가진 학부모와 자녀
        AppUser parent = saveParent();
        Child child = childRepository.save(Child.create(parent, "테스트 학생"));
        entityManager.flush();

        // when: DB에 저장된 Enum 값을 문자열로 직접 조회
        String storedValues = jdbcTemplate.queryForObject("""
                SELECT CONCAT(
                    app_user.role, ',',
                    app_user.status, ',',
                    child.swim_level, ',',
                    child.status
                )
                FROM app_user
                JOIN child ON child.parent_id = app_user.id
                WHERE child.id = ?
                """, String.class, child.getId());

        // then: Enum 이름이 숫자가 아닌 문자열로 저장
        assertThat(storedValues)
                .isEqualTo("PARENT,INVITED,UNASSESSED,ACTIVE");
    }

    @Test
    void referencedParentCannotBeDeleted() {
        // given: 자녀가 참조 중인 학부모
        AppUser parent = saveParent();
        childRepository.save(Child.create(parent, "테스트 학생"));
        Long parentId = parent.getId();
        entityManager.flush();
        entityManager.clear();

        // when: 참조 중인 학부모 삭제를 요청
        appUserRepository.deleteById(parentId);

        // then: FK의 ON DELETE RESTRICT로 실제 삭제가 차단
        assertThatThrownBy(appUserRepository::flush)
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void childCannotBeStoredWithoutParentId() {
        // given: 필수 자녀 컬럼은 채웠지만 대표 학부모 ID가 없는 INSERT 문

        // when: parent_id를 NULL로 지정해 자녀를 직접 저장
        // then: MySQL NOT NULL 제약이 저장을 거부하고 행이 남지 않음
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO child (
                    parent_id,
                    name,
                    swim_level,
                    status,
                    created_at,
                    updated_at
                ) VALUES (
                    NULL,
                    '대표 학부모 없는 학생',
                    'UNASSESSED',
                    'ACTIVE',
                    UTC_TIMESTAMP(6),
                    UTC_TIMESTAMP(6)
                )
                """))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM child WHERE name = '대표 학부모 없는 학생'",
                Long.class
        )).isZero();
    }

    private AppUser saveParent() {
        return appUserRepository.save(
                AppUser.createInvitedParent("테스트 학부모", null, null)
        );
    }
}
