package com.ssams.auth.security;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

public final class SsamsPrincipal implements UserDetails, CredentialsContainer {

	@Serial
	private static final long serialVersionUID = 1L;

	private final Long userId;
	private final String loginId;
	private final UserRole role;
	private final String preferredLang;
	private final boolean enabled;
	private final List<GrantedAuthority> authorities;
	private String password;

	private SsamsPrincipal(
		Long userId,
		String loginId,
		String password,
		UserRole role,
		String preferredLang,
		boolean enabled
	) {
		this.userId = Objects.requireNonNull(userId);
		this.loginId = Objects.requireNonNull(loginId);
		this.password = Objects.requireNonNull(password);
		this.role = Objects.requireNonNull(role);
		this.preferredLang = Objects.requireNonNull(preferredLang);
		this.enabled = enabled;
		this.authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
	}

	public static SsamsPrincipal from(AppUser user) {
		return new SsamsPrincipal(
			user.getId(),
			user.getLoginId(),
			user.getPasswordHash(),
			user.getRole(),
			user.getPreferredLang(),
			user.getStatus() == UserStatus.ACTIVE
		);
	}

	public Long getUserId() {
		return userId;
	}

	public UserRole getRole() {
		return role;
	}

	public String getPreferredLang() {
		return preferredLang;
	}

	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return authorities;
	}

	@Override
	public String getPassword() {
		return password;
	}

	@Override
	public String getUsername() {
		return loginId;
	}

	@Override
	public boolean isEnabled() {
		return enabled;
	}

	@Override
	// 로그인 완료 후 비밀번호 해시 제거
	public void eraseCredentials() {
		password = null;
	}

	@Override
	public String toString() {
		return "SsamsPrincipal{userId=" + userId + ", role=" + role + '}';
	}
}
