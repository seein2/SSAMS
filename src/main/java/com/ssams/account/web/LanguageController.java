package com.ssams.account.web;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Controller
public class LanguageController {

    private static final Set<String> SAFE_RETURN_PATHS = Set.of(
            "/",
            "/login",
            "/settings",
            "/settings/password",
            "/invitations/complete",
            "/invitations/complete/account",
            "/admin",
            "/admin/children",
            "/admin/children/new",
            "/admin/notices",
            "/admin/notices/new",
            "/admin/schedule",
            "/admin/schedule/closures",
            "/admin/schedule/lessons",
            "/admin/schedule/lessons/new",
            "/admin/schedule/events",
            "/admin/schedule/events/new",
            "/coach",
            "/coach/schedule",
            "/coach/notices",
            "/attendance",
            "/records/main",
            "/records/main/history",
            "/records/interval",
            "/records/interval/session",
            "/parent",
            "/parent/children",
            "/access-denied"
    );
    private static final List<Pattern> SAFE_RETURN_PATH_PATTERNS = List.of(
            "/settings(?:/password)?\\?childId=[1-9][0-9]{0,18}",
            "/coach/schedule\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/coach/notices(?:\\?page=(?:0|[1-9][0-9]{0,9})|/[1-9][0-9]{0,18})",
            "/parent/children/[1-9][0-9]{0,18}"
                    + "(?:\\?stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)"
                    + "&distanceM=(?:25|50|100|200))?",
            "/parent/children/[1-9][0-9]{0,18}/schedule\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/parent/children/[1-9][0-9]{0,18}/records"
                    + "(?:\\?tab=(?:main|interval)"
                    + "&stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)"
                    + "&distanceM=(?:25|50|100|200)&page=[0-9]{1,10})?",
            "/admin/children/[1-9][0-9]{0,18}(?:/edit)?",
            "/admin/notices(?:\\?page=(?:0|[1-9][0-9]{0,9})"
                    + "|/[1-9][0-9]{0,18}(?:/edit)?)",
            "/parent/children/[1-9][0-9]{0,18}/notices"
                    + "(?:\\?page=(?:0|[1-9][0-9]{0,9})"
                    + "|/[1-9][0-9]{0,18})?",
            "/admin/schedule/lessons/[1-9][0-9]{0,18}(?:/end)?",
            "/admin/schedule/lessons/[1-9][0-9]{0,18}\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/admin/schedule/events/[1-9][0-9]{0,18}(?:/edit)?",
            "/admin/schedule/events/new\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/admin/schedule\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/admin/schedule/closures\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/attendance/lessons/[1-9][0-9]{0,18}/occurrences/\\d{4}-\\d{2}-\\d{2}",
            "/attendance\\?date=\\d{4}-\\d{2}-\\d{2}",
            "/records/main\\?measuredOn=\\d{4}-\\d{2}-\\d{2}&stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)&distanceM=(?:25|50|100|200)",
            "/records/main/[1-9][0-9]{0,18}/(?:edit|delete)",
            "/records/main/history\\?page=[0-9]{1,10}",
            "/records/interval/[1-9][0-9]{0,18}"
    ).stream().map(Pattern::compile).toList();
    private static final Pattern RECORD_HISTORY_FILTER_PATH = Pattern.compile(
            "/records/main/history\\?page=[0-9]{1,10}"
                    + "&measuredOn=(?:\\d{4}-\\d{2}-\\d{2})?"
                    + "&childName=(?:[A-Za-z0-9.*_+\\-]|%[0-9A-Fa-f]{2}){0,1200}"
                    + "&distanceM=(?:25|50|100|200)?"
                    + "&stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)?"
    );
    private static final Pattern INTERVAL_HISTORY_FILTER_PATH = Pattern.compile(
            "/records/interval\\?page=[0-9]{1,10}"
                    + "&performedOn=(?:\\d{4}-\\d{2}-\\d{2})?"
                    + "&childName=(?:[A-Za-z0-9.*_+\\-]|%[0-9A-Fa-f]{2}){0,1200}"
    );

    private final LanguageSession languageSession;
    private final AccountSettingsService preferenceService;

    public LanguageController(
            LanguageSession languageSession,
            AccountSettingsService preferenceService
    ) {
        this.languageSession = languageSession;
        this.preferenceService = preferenceService;
    }

    @PostMapping("/language")
    void changeLanguage(
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String returnTo,
            @RequestParam(defaultValue = "false") boolean inPlace,
            Authentication authentication,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        SupportedLanguage selected = SupportedLanguage.fromCodeOrKorean(language);

        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof SsamsPrincipal principal) {
            preferenceService.changePreferredLanguage(principal.getUserId(), selected);
            languageSession.restorePersisted(request, response, selected);
        } else {
            languageSession.selectExplicitly(request, response, selected);
        }

        if (inPlace) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, safeReturnPath(returnTo));
    }

    private static String safeReturnPath(String returnTo) {
        // 학생 이름의 URL 인코딩으로 길어지는 기록 검색 경로만 일반 길이 제한을 넘길 수 있다.
        if (returnTo != null && returnTo.length() <= 1400
                && (RECORD_HISTORY_FILTER_PATH.matcher(returnTo).matches()
                    || INTERVAL_HISTORY_FILTER_PATH.matcher(returnTo).matches())) {
            return returnTo;
        }
        if (returnTo == null || returnTo.length() > 128) {
            return "/";
        }
        return SAFE_RETURN_PATHS.contains(returnTo)
                || SAFE_RETURN_PATH_PATTERNS.stream().anyMatch(pattern -> pattern.matcher(returnTo).matches())
                ? returnTo : "/";
    }
}
