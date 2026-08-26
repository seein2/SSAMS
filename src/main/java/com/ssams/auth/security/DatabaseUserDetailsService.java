package com.ssams.auth.security;

import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DatabaseUserDetailsService implements UserDetailsService {

	private static final String INVALID_CREDENTIALS = "Invalid credentials";

	private final AppUserRepository appUserRepository;

	public DatabaseUserDetailsService(AppUserRepository appUserRepository) {
		this.appUserRepository = appUserRepository;
	}

	@Override
	@Transactional(readOnly = true)
	public UserDetails loadUserByUsername(String loginId) throws UsernameNotFoundException {
		AppUser user = appUserRepository.findByLoginId(loginId)
			.orElseThrow(() -> new UsernameNotFoundException(INVALID_CREDENTIALS));

		return SsamsPrincipal.from(user);
	}
}
