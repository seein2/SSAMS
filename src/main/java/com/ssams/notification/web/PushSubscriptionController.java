package com.ssams.notification.web;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.notification.application.PushSubscriptionService;
import com.ssams.notification.config.WebPushConfiguration;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;

@RestController
@RequestMapping("/parent/push-subscription")
public class PushSubscriptionController {

    private static final String DEVICE_COOKIE = "SSAMS_PUSH_DEVICE";
    private final PushSubscriptionService subscriptions;
    private final WebPushConfiguration.Settings settings;

    public PushSubscriptionController(PushSubscriptionService subscriptions, WebPushConfiguration.Settings settings) {
        this.subscriptions = subscriptions;
        this.settings = settings;
    }

    @GetMapping
    public State state(@AuthenticationPrincipal SsamsPrincipal principal,
                       HttpServletRequest request, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        String token = deviceToken(request);
        boolean subscribed = subscriptions.isSubscribed(principal.getUserId(), token);
        if (subscribed) writeCookie(request, response, token);
        return new State(settings.enabled(), settings.enabled() ? settings.publicKey() : "", subscribed);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(@AuthenticationPrincipal SsamsPrincipal principal, @Valid @RequestBody SubscriptionForm form,
                          HttpServletRequest request, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        String token = subscriptions.subscribe(principal.getUserId(), deviceToken(request),
                form.endpoint(), form.p256dh(), form.auth());
        writeCookie(request, response, token);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(@AuthenticationPrincipal SsamsPrincipal principal,
                            HttpServletRequest request, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        subscriptions.unsubscribe(principal.getUserId(), deviceToken(request));
        writeCookie(request, response, null);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public void invalidSubscription() {
    }

    @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public void conflictingSubscription() {
    }

    private static String deviceToken(HttpServletRequest request) {
        Cookie cookie = WebUtils.getCookie(request, DEVICE_COOKIE);
        return cookie == null ? null : cookie.getValue();
    }

    private static void writeCookie(HttpServletRequest request, HttpServletResponse response, String token) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(DEVICE_COOKIE, token == null ? "" : token)
                .path("/").httpOnly(true).secure(request.isSecure()).sameSite("Lax")
                .maxAge(token == null ? Duration.ZERO : Duration.ofDays(365)).build().toString());
    }

    public record State(boolean configured, String publicKey, boolean subscribed) {
    }

    public record SubscriptionForm(@NotBlank @Size(max = 2048) String endpoint,
                                   @NotBlank @Size(max = 87) String p256dh,
                                   @NotBlank @Size(max = 22) String auth) {
        @Override
        public String toString() { return "SubscriptionForm{subscription=[REDACTED]}"; }
    }
}
