package com.ssams.account.repository;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByLoginId(String loginId);

    boolean existsByLoginId(String loginId);

    boolean existsByIdAndRoleAndStatus(Long id, UserRole role, UserStatus status);

    boolean existsByIdAndStatus(Long id, UserStatus status);

    List<AppUser> findAllByRoleAndStatusInOrderByNameAscIdAsc(
            UserRole role,
            Collection<UserStatus> statuses
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT appUser FROM AppUser appUser WHERE appUser.id = :userId")
    Optional<AppUser> findByIdForUpdate(@Param("userId") Long userId);
}
