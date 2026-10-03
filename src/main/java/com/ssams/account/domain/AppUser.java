package com.ssams.account.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Objects;

@Entity
@Table(
        name = "app_user",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_app_user_login_id",
                columnNames = "login_id"
        )
)
public class AppUser extends BaseTimeEntity {

    private static final String KOREAN_LANGUAGE = "ko";
    private static final String ENGLISH_LANGUAGE = "en";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private UserRole role;

    @Column(name = "login_id", length = 100)
    private String loginId;

    @Column(name = "password_hash", length = 255)
    private String passwordHash;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "phone", nullable = true, length = 30)
    private String phone;

    @Column(name = "email", nullable = true, length = 254)
    private String email;

    @Column(name = "preferred_lang", nullable = false, length = 10)
    private String preferredLang = KOREAN_LANGUAGE;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private UserStatus status = UserStatus.INVITED;

    protected AppUser() {
    }

    // 초대 대기 중인 학부모 계정 생성
    public static AppUser createInvitedParent(String name, String phone, String email) {
        AppUser user = new AppUser();
        user.role = UserRole.PARENT;
        user.name = requireText(name, "name");
        user.phone = nullableText(phone);
        user.email = nullableText(email);
        user.preferredLang = KOREAN_LANGUAGE;
        user.status = UserStatus.INVITED;
        return user;
    }

    // 관리자 계정 생성
    public static AppUser createAdmin(String loginId, String encodedPassword, String name) {
        AppUser user = new AppUser();
        user.role = UserRole.ADMIN;
        user.loginId = requireText(loginId, "loginId");
        user.passwordHash = requireText(encodedPassword, "encodedPassword");
        user.name = requireText(name, "name");
        user.preferredLang = KOREAN_LANGUAGE;
        user.status = UserStatus.ACTIVE;
        return user;
    }

    // 코치 계정 생성
    public static AppUser createCoach(String loginId, String encodedPassword, String name) {
        AppUser user = new AppUser();
        user.role = UserRole.COACH;
        user.loginId = requireText(loginId, "loginId");
        user.passwordHash = requireText(encodedPassword, "encodedPassword");
        user.name = requireText(name, "name");
        user.preferredLang = KOREAN_LANGUAGE;
        user.status = UserStatus.ACTIVE;
        return user;
    }

    // 계정 활성화
    public void completeInvitation(String loginId, String encodedPassword) {
        if (!isInvitedParent()) {
            throw new IllegalStateException("초대 대기 중인 학부모 계정만 활성화할 수 있습니다.");
        }
        if (this.loginId != null || passwordHash != null) {
            throw new IllegalStateException("초대 대기 계정에는 자격증명이 없어야 합니다.");
        }

        String completedLoginId = requireText(loginId, "loginId");
        String completedPasswordHash = requireText(encodedPassword, "encodedPassword");

        this.loginId = completedLoginId;
        passwordHash = completedPasswordHash;
        status = UserStatus.ACTIVE;
    }

    public void changePassword(String encodedPassword) {
        if (status != UserStatus.ACTIVE) {
            throw new IllegalStateException("Active account is required");
        }
        passwordHash = requireText(encodedPassword, "encodedPassword");
    }

    public boolean isInvitedParent() {
        return role == UserRole.PARENT && status == UserStatus.INVITED;
    }

    public boolean isEligibleRepresentativeParent() {
        return role == UserRole.PARENT && (status == UserStatus.INVITED || status == UserStatus.ACTIVE);
    }

    public void changePreferredLanguage(String preferredLanguage) {
        if (!KOREAN_LANGUAGE.equals(preferredLanguage)
                && !ENGLISH_LANGUAGE.equals(preferredLanguage)) {
            throw new IllegalArgumentException("Unsupported preferred language");
        }
        preferredLang = preferredLanguage;
    }

    // 계정 비활성화
    public void suspend() {
        if (status != UserStatus.ACTIVE) {
            throw new IllegalStateException("활성화된 계정만 비활성화할 수 있습니다. 상태: " + status);
        }

        status = UserStatus.SUSPENDED;
    }

    // 계정 탈퇴
    public void withdraw() {
        if (status == UserStatus.INVITED) {
            throw new IllegalStateException("초대 대기 계정은 탈퇴 처리할 수 없습니다.");
        }
        status = UserStatus.WITHDRAWN;
    }

    public Long getId() {
        return id;
    }

    public String getLoginId() {
        return loginId;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getName() {
        return name;
    }

    public String getPhone() {
        return phone;
    }

    public String getEmail() {
        return email;
    }

    public String getPreferredLang() {
        return preferredLang;
    }

    public UserRole getRole() {
        return role;
    }

    public UserStatus getStatus() {
        return status;
    }

    private static String requireText(String value, String fieldName) {
        Objects.requireNonNull(value, fieldName + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value;
    }

    private static String nullableText(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

}
