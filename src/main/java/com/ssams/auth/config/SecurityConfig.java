package com.ssams.auth.config;

import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.savedrequest.NullRequestCache;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	@Bean
	PasswordEncoder passwordEncoder() {
		return PasswordEncoderFactories.createDelegatingPasswordEncoder();
	}

	@Bean
	AuthenticationManager authenticationManager(
		UserDetailsService userDetailsService,
		PasswordEncoder passwordEncoder
	) {
		DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
		provider.setPasswordEncoder(passwordEncoder);
		return new ProviderManager(provider);
	}

	@Bean
	SecurityFilterChain securityFilterChain(
		HttpSecurity http,
		AuthenticationManager authenticationManager,
		RoleBasedAuthenticationSuccessHandler successHandler,
		SafeAuthenticationFailureHandler failureHandler,
		SafeAuthenticationEntryPoint authenticationEntryPoint,
		SafeAccessDeniedHandler accessDeniedHandler
	) throws Exception {
		return http
			.authenticationManager(authenticationManager)
			.authorizeHttpRequests(authorize -> authorize
				.requestMatchers(HttpMethod.POST, "/language").permitAll()
				.requestMatchers(HttpMethod.GET, "/not-found").permitAll()
				.requestMatchers(HttpMethod.HEAD, "/not-found").permitAll()
				.requestMatchers(
					HttpMethod.GET,
					"/invitations/complete",
					"/invitations/complete/account"
				).anonymous()
				.requestMatchers(
					HttpMethod.POST,
					"/invitations/complete/verify",
					"/invitations/complete/account",
					"/invitations/complete/restart"
				).anonymous()
				.requestMatchers(
					"/", "/login", "/access-denied", "/error",
					"/css/**", "/js/**", "/images/**", "/favicon.ico",
					"/actuator/health", "/actuator/health/**"
				).permitAll()
				.requestMatchers("/attendance", "/attendance/**")
					.hasAnyRole("ADMIN", "COACH")
				.requestMatchers("/records", "/records/**")
					.hasAnyRole("ADMIN", "COACH")
				.requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
				.requestMatchers("/coach", "/coach/**").hasAnyRole("ADMIN", "COACH")
				.requestMatchers("/parent", "/parent/**").hasRole("PARENT")
				.requestMatchers("/common/**").authenticated()
				.anyRequest().denyAll()
			)
			.formLogin(form -> form
				.loginPage("/login")
				.loginProcessingUrl("/login")
				.usernameParameter("loginId")
				.passwordParameter("password")
				.successHandler(successHandler)
				.failureHandler(failureHandler)
				.permitAll()
			)
			.logout(logout -> logout
				.logoutUrl("/logout")
				.logoutSuccessUrl("/login?logout")
				.invalidateHttpSession(true)
				.clearAuthentication(true)
				.deleteCookies("JSESSIONID")
				.permitAll()
			)
			.exceptionHandling(exceptions -> exceptions
				.authenticationEntryPoint(authenticationEntryPoint)
				.accessDeniedHandler(accessDeniedHandler)
			)
			.requestCache(cache -> cache
				.requestCache(new NullRequestCache())
			)
			.sessionManagement(session -> session
				.sessionFixation(fixation -> fixation.changeSessionId())
			)
			.build();
	}
}
