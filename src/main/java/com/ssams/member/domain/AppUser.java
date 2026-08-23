package com.ssams.member.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Id;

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

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private UserRole role;

    @Column(name = "login_id", nullable = false, length = 100)
    private String loginId;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "phone", nullable = true, length = 30)
    private String phone;

    @Column(name = "email", nullable = true, length = 254)
    private String email;

    @Column(name = "preferred_lang", nullable = false, length = 10)
    private String preferredLang = "ko";

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private UserStatus status = UserStatus.INVITED;

    protected AppUser() {
    }

    public static AppUser createParent(String loginId, String passwordHash, String name) {
        AppUser user = new AppUser();
        user.role = UserRole.PARENT;
        user.loginId = Objects.requireNonNull(loginId);
        user.passwordHash = Objects.requireNonNull(passwordHash);
        user.name = Objects.requireNonNull(name);
        user.preferredLang = "ko";
        user.status = UserStatus.INVITED;
        return user;
    }

    public Long getId() {
        return id;
    }
}
