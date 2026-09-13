package com.ssams.account.web;

import com.ssams.account.application.AccountLanguagePreferenceService;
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

import java.util.Set;
import java.util.regex.Pattern;

@Controller
public class LanguageController {

    private static final Set<String> SAFE_RETURN_PATHS = Set.of(
            "/",
            "/login",
            "/settings",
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
    private static final Pattern SETTINGS_PATH = Pattern.compile(
            "/settings\\?childId=[1-9][0-9]{0,18}"
    );
    private static final Pattern COACH_SCHEDULE_PATH = Pattern.compile(
            "/coach/schedule\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern COACH_NOTICE_PATH = Pattern.compile(
            "/coach/notices(?:\\?page=(?:0|[1-9][0-9]{0,9})|/[1-9][0-9]{0,18})"
    );
    private static final Pattern CHILD_DASHBOARD_PATH = Pattern.compile(
            "/parent/children/[1-9][0-9]{0,18}"
                    + "(?:\\?stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)"
                    + "&distanceM=(?:25|50|100|200))?"
    );
    private static final Pattern PARENT_SCHEDULE_PATH = Pattern.compile(
            "/parent/children/[1-9][0-9]{0,18}/schedule\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern PARENT_RECORD_PATH = Pattern.compile(
            "/parent/children/[1-9][0-9]{0,18}/records"
                    + "(?:\\?tab=(?:main|interval)"
                    + "&stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)"
                    + "&distanceM=(?:25|50|100|200)&page=[0-9]{1,10})?"
    );
    private static final Pattern ADMIN_CHILD_PATH = Pattern.compile(
            "/admin/children/[1-9][0-9]{0,18}(?:/edit)?"
    );
    private static final Pattern ADMIN_NOTICE_PATH = Pattern.compile(
            "/admin/notices(?:\\?page=(?:0|[1-9][0-9]{0,9})"
                    + "|/[1-9][0-9]{0,18}(?:/edit)?)"
    );
    private static final Pattern PARENT_NOTICE_PATH = Pattern.compile(
            "/parent/children/[1-9][0-9]{0,18}/notices"
                    + "(?:\\?page=(?:0|[1-9][0-9]{0,9})"
                    + "|/[1-9][0-9]{0,18})?"
    );
    private static final Pattern RECURRING_LESSON_PATH = Pattern.compile(
            "/admin/schedule/lessons/[1-9][0-9]{0,18}(?:/end)?"
    );
    private static final Pattern RECURRING_LESSON_DATE_PATH = Pattern.compile(
            "/admin/schedule/lessons/[1-9][0-9]{0,18}\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern SCHEDULE_EVENT_PATH = Pattern.compile(
            "/admin/schedule/events/[1-9][0-9]{0,18}(?:/edit)?"
    );
    private static final Pattern SCHEDULE_EVENT_CREATE_PATH = Pattern.compile(
            "/admin/schedule/events/new\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern ADMIN_SCHEDULE_PATH = Pattern.compile(
            "/admin/schedule\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern ADMIN_SCHEDULE_CLOSURE_PATH = Pattern.compile(
            "/admin/schedule/closures\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern ATTENDANCE_REGISTER_PATH = Pattern.compile(
            "/attendance/lessons/[1-9][0-9]{0,18}/occurrences/\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern ATTENDANCE_DAY_PATH = Pattern.compile(
            "/attendance\\?date=\\d{4}-\\d{2}-\\d{2}"
    );
    private static final Pattern RECORD_REGISTER_PATH = Pattern.compile(
            "/records/main\\?measuredOn=\\d{4}-\\d{2}-\\d{2}&stroke=(?:FREESTYLE|BACKSTROKE|BREASTSTROKE|BUTTERFLY)&distanceM=(?:25|50|100|200)"
    );
    private static final Pattern RECORD_DETAIL_PATH = Pattern.compile(
            "/records/main/[1-9][0-9]{0,18}/(?:edit|delete)"
    );
    private static final Pattern RECORD_HISTORY_PATH = Pattern.compile(
            "/records/main/history\\?page=[0-9]{1,10}"
    );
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
    private static final Pattern INTERVAL_DETAIL_PATH = Pattern.compile(
            "/records/interval/[1-9][0-9]{0,18}"
    );

    private final LanguageSession languageSession;
    private final AccountLanguagePreferenceService preferenceService;

    public LanguageController(
            LanguageSession languageSession,
            AccountLanguagePreferenceService preferenceService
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
        // Only this canonical local path may exceed the general limit because a
        // percent-encoded student name can take up to 900 characters.
        if (returnTo != null && returnTo.length() <= 1400
                && (RECORD_HISTORY_FILTER_PATH.matcher(returnTo).matches()
                    || INTERVAL_HISTORY_FILTER_PATH.matcher(returnTo).matches())) {
            return returnTo;
        }
        if (returnTo == null || returnTo.length() > 128) {
            return "/";
        }
        if (SAFE_RETURN_PATHS.contains(returnTo)
                || COACH_SCHEDULE_PATH.matcher(returnTo).matches()
                || COACH_NOTICE_PATH.matcher(returnTo).matches()
                || SETTINGS_PATH.matcher(returnTo).matches()
                || CHILD_DASHBOARD_PATH.matcher(returnTo).matches()
                || PARENT_SCHEDULE_PATH.matcher(returnTo).matches()
                || PARENT_RECORD_PATH.matcher(returnTo).matches()
                || ADMIN_CHILD_PATH.matcher(returnTo).matches()
                || ADMIN_NOTICE_PATH.matcher(returnTo).matches()
                || PARENT_NOTICE_PATH.matcher(returnTo).matches()
                || RECURRING_LESSON_PATH.matcher(returnTo).matches()
                || RECURRING_LESSON_DATE_PATH.matcher(returnTo).matches()
                || ADMIN_SCHEDULE_CLOSURE_PATH.matcher(returnTo).matches()
                || ADMIN_SCHEDULE_PATH.matcher(returnTo).matches()
                || ATTENDANCE_DAY_PATH.matcher(returnTo).matches()
                || ATTENDANCE_REGISTER_PATH.matcher(returnTo).matches()
                || RECORD_REGISTER_PATH.matcher(returnTo).matches()
                || RECORD_DETAIL_PATH.matcher(returnTo).matches()
                || RECORD_HISTORY_PATH.matcher(returnTo).matches()
                || INTERVAL_DETAIL_PATH.matcher(returnTo).matches()
                || SCHEDULE_EVENT_CREATE_PATH.matcher(returnTo).matches()
                || SCHEDULE_EVENT_PATH.matcher(returnTo).matches()) {
            return returnTo;
        }
        return "/";
    }
}
