package com.ssams.auth.config;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.notification.application.PushSubscriptionService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.server.Cookie;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.Supplier;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ServerProperties.class)
public class SecurityConfig {

	private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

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
		SafeAccessDeniedHandler accessDeniedHandler,
		ObjectProvider<PushSubscriptionService> pushSubscriptions,
		ObjectProvider<AppUserRepository> appUsers,
		ServerProperties serverProperties
	) throws Exception {
		return http
			.authenticationManager(authenticationManager)
			.csrf(csrf -> csrf.csrfTokenRequestHandler(new NoticeMultipartCsrfHandler()))
			.authorizeHttpRequests(authorize -> authorize
				.requestMatchers(HttpMethod.GET, "/manifest.webmanifest", "/service-worker.js").permitAll()
				.requestMatchers(HttpMethod.HEAD, "/manifest.webmanifest", "/service-worker.js").permitAll()
				.requestMatchers(HttpMethod.GET, "/settings", "/settings/password").authenticated()
				.requestMatchers(HttpMethod.POST, "/settings/password").authenticated()
				.requestMatchers(HttpMethod.POST, "/language").permitAll()
				.requestMatchers(HttpMethod.GET, "/not-found").permitAll()
				.requestMatchers(HttpMethod.HEAD, "/not-found").permitAll()
				// 이미지 컨트롤러가 매 요청의 계정·소유권을 확인하고 거부 사유를 같은 404로 통일한다.
				.requestMatchers(HttpMethod.GET, "/notice-images/*/*").permitAll()
				.requestMatchers(HttpMethod.HEAD, "/notice-images/*/*").permitAll()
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
				.requestMatchers("/records/main/*/delete")
					.hasRole("ADMIN")
				.requestMatchers("/records", "/records/**")
					.hasAnyRole("ADMIN", "COACH")
				.requestMatchers(HttpMethod.GET, "/internal/analytics").hasRole("ADMIN")
				.requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
				.requestMatchers(HttpMethod.GET, "/coach", "/coach/schedule", "/coach/notices", "/coach/notices/*")
					.hasAnyRole("ADMIN", "COACH")
				.requestMatchers(HttpMethod.HEAD, "/coach", "/coach/schedule", "/coach/notices", "/coach/notices/*")
					.hasAnyRole("ADMIN", "COACH")
				.requestMatchers("/parent", "/parent/**").hasRole("PARENT")
				.requestMatchers("/common/**").authenticated()
				.anyRequest().denyAll()
			)
			.formLogin(form -> form
				.loginPage("/login")
				.loginProcessingUrl("/login")
				.usernameParameter("loginId")
				.passwordParameter("password")
				.successHandler((request, response, authentication) -> {
					String deviceToken = pushDeviceToken(request);
					if (deviceToken != null && authentication.getPrincipal() instanceof SsamsPrincipal principal
							&& pushSubscriptions.getObject().disconnectOtherAccount(deviceToken, principal.getUserId())) {
						clearPushDeviceCookie(request, response);
					}
					successHandler.onAuthenticationSuccess(request, response, authentication);
				})
				.failureHandler(failureHandler)
				.permitAll()
			)
			.logout(logout -> logout
				.logoutUrl("/logout")
				.logoutSuccessUrl("/login?logout")
				.addLogoutHandler((request, response, authentication) -> {
					String deviceToken = pushDeviceToken(request);
					if (deviceToken != null) {
						try {
							pushSubscriptions.getObject().disconnectDevice(deviceToken);
							clearPushDeviceCookie(request, response);
						} catch (RuntimeException exception) {
							// 기기 정리 실패가 세션 종료를 막지 않으며 다시 해제할 쿠키는 보존한다.
							log.warn("notice_push outcome=logout_cleanup_failed");
						}
					}
				})
				.invalidateHttpSession(true)
				.clearAuthentication(true)
				.deleteCookies("JSESSIONID")
				.permitAll()
			)
			.exceptionHandling(exceptions -> exceptions
				.authenticationEntryPoint(authenticationEntryPoint)
				.accessDeniedHandler((request, response, exception) -> {
					if (NoticeMultipartCsrfHandler.isNoticeMultipart(request)) {
						// 오류 화면으로 forward하면 거부된 multipart를 MVC가 다시 파싱하므로 여기서 끝낸다.
						log.warn("security_event=access_denied area=admin");
						SensitiveResponseHeaders.preventCaching(response);
						response.setStatus(HttpServletResponse.SC_FORBIDDEN);
					} else {
						accessDeniedHandler.handle(request, response, exception);
					}
				})
			)
			.requestCache(cache -> cache
				.requestCache(new NullRequestCache())
			)
			.sessionManagement(session -> session
				.sessionFixation(fixation -> fixation.changeSessionId())
			)
			.addFilterAfter(new SessionCookieRenewalFilter(
				serverProperties.getServlet().getSession().getCookie()), AuthorizationFilter.class)
			.addFilterBefore(new ActiveAccountFilter(appUsers), AuthorizationFilter.class)
			.build();
	}

	private static final class ActiveAccountFilter extends OncePerRequestFilter {

		private final ObjectProvider<AppUserRepository> appUsers;

		private ActiveAccountFilter(ObjectProvider<AppUserRepository> appUsers) {
			this.appUsers = appUsers;
		}

		@Override
		protected boolean shouldNotFilter(HttpServletRequest request) {
			if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
			String path = request.getRequestURI().substring(request.getContextPath().length());
			return path.equals("/login") || path.equals("/logout") || path.equals("/access-denied")
				|| path.equals("/error") || path.equals("/not-found")
				|| path.startsWith("/css/") || path.startsWith("/js/") || path.startsWith("/images/")
				|| path.equals("/favicon.ico") || path.equals("/manifest.webmanifest")
				|| path.equals("/service-worker.js") || path.startsWith("/actuator/")
				|| path.startsWith("/notice-images/");
		}

		@Override
		protected void doFilterInternal(
			HttpServletRequest request, HttpServletResponse response, FilterChain filterChain
		) throws ServletException, IOException {
			if (SecurityContextHolder.getContext().getAuthentication() != null
					&& SecurityContextHolder.getContext().getAuthentication().getPrincipal() instanceof SsamsPrincipal principal
					&& !appUsers.getObject().existsByIdAndStatus(principal.getUserId(), UserStatus.ACTIVE)) {
				throw new AccessDeniedException("Active account is required");
			}
			filterChain.doFilter(request, response);
		}
	}

	private static String pushDeviceToken(HttpServletRequest request) {
		jakarta.servlet.http.Cookie cookie = WebUtils.getCookie(request, "SSAMS_PUSH_DEVICE");
		return cookie == null ? null : cookie.getValue();
	}

	private static void clearPushDeviceCookie(HttpServletRequest request, HttpServletResponse response) {
		response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from("SSAMS_PUSH_DEVICE", "")
			.path("/").httpOnly(true).secure(request.isSecure()).sameSite("Lax").maxAge(0).build().toString());
	}

	private static final class SessionCookieRenewalFilter extends OncePerRequestFilter {

		private final Cookie cookie;
		private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();

		private SessionCookieRenewalFilter(Cookie cookie) {
			this.cookie = cookie;
		}

		@Override
		protected boolean shouldNotFilter(HttpServletRequest request) {
			// CSRF·인가 오류 화면으로 내부 전달된 요청에서는 쿠키를 갱신하지 않는다.
			if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
			// 정적 파일·상태 확인에서는 갱신하지 않아 캐시 응답에 세션 쿠키를 넣지 않는다.
			String path = request.getServletPath();
			return path.startsWith("/css/") || path.startsWith("/js/") || path.startsWith("/images/")
				|| path.equals("/favicon.ico") || path.equals("/manifest.webmanifest") || path.equals("/service-worker.js")
				|| path.equals("/actuator") || path.startsWith("/actuator/");
		}

		@Override
		protected void doFilterInternal(
			HttpServletRequest request, HttpServletResponse response, FilterChain filterChain
		) throws ServletException, IOException {
			HttpSession session = request.getSession(false);
			if (session != null
					&& trustResolver.isAuthenticated(SecurityContextHolder.getContext().getAuthentication())
					&& cookie.getMaxAge() != null && cookie.getMaxAge().isPositive()) {
				String path = cookie.getPath() != null ? cookie.getPath() : request.getContextPath();
				ResponseCookie renewed = ResponseCookie
					.from(cookie.getName() != null ? cookie.getName() : "JSESSIONID", session.getId())
					.path(path.isEmpty() ? "/" : path)
					.domain(cookie.getDomain())
					.maxAge(cookie.getMaxAge())
					.secure(request.isSecure() || Boolean.TRUE.equals(cookie.getSecure()))
					.httpOnly(!Boolean.FALSE.equals(cookie.getHttpOnly()))
					.sameSite(cookie.getSameSite() != null ? cookie.getSameSite().attributeValue() : null)
					.partitioned(Boolean.TRUE.equals(cookie.getPartitioned()))
					.build();
				// 응답이 커밋되기 전에 갱신한다. 로그인·로그아웃·접근 거부는 앞선 필터에서 처리된다.
				response.addHeader(HttpHeaders.SET_COOKIE, renewed.toString());
			}
			filterChain.doFilter(request, response);
		}
	}

	private static final class NoticeMultipartCsrfHandler implements CsrfTokenRequestHandler {

		private final XorCsrfTokenRequestAttributeHandler delegate = new XorCsrfTokenRequestAttributeHandler();

		@Override
		public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> token) {
			delegate.handle(request, response, token);
		}

		@Override
		public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
			if (!isNoticeMultipart(request) || request.getHeader(token.getHeaderName()) != null) {
				return delegate.resolveCsrfTokenValue(request, token);
			}
			String queryToken = queryToken(request.getQueryString(), token.getParameterName());
			if (queryToken == null) return null;
			// Tomcat의 getParameter는 query 값이 있어도 multipart 전체를 파싱하므로 CSRF 값만 가로챈다.
			return delegate.resolveCsrfTokenValue(new HttpServletRequestWrapper(request) {
				@Override
				public String getParameter(String name) {
					return token.getParameterName().equals(name) ? queryToken : super.getParameter(name);
				}
			}, token);
		}

		private static boolean isNoticeMultipart(HttpServletRequest request) {
			String contentType = request.getContentType();
			String path = request.getRequestURI().substring(request.getContextPath().length());
			return HttpMethod.POST.matches(request.getMethod())
					&& contentType != null
					&& contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")
					&& path.matches("/admin/notices(?:/[0-9]+)?");
		}

		private static String queryToken(String query, String parameterName) {
			if (query == null || query.isEmpty()) return null;
			String found = null;
			try {
				for (String part : query.split("&", -1)) {
					int separator = part.indexOf('=');
					String rawName = separator < 0 ? part : part.substring(0, separator);
					String name = URLDecoder.decode(rawName, StandardCharsets.UTF_8);
					if (!parameterName.equals(name)) continue;
					if (found != null || separator < 0) return null;
					found = URLDecoder.decode(part.substring(separator + 1), StandardCharsets.UTF_8);
					if (found.isEmpty()) return null;
				}
				return found;
			} catch (IllegalArgumentException exception) {
				return null;
			}
		}
	}
}
