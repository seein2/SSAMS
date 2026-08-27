package com.ssams.child.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.MyChildrenService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.util.Map;

@Controller
public class MyChildrenController {

    private static final Map<SwimLevel, String> SWIM_LEVEL_LABELS = Map.of(
            SwimLevel.UNASSESSED, "미정",
            SwimLevel.WHITE, "흰색",
            SwimLevel.YELLOW, "노란색",
            SwimLevel.BLUE, "파란색",
            SwimLevel.RED, "빨간색",
            SwimLevel.BLACK, "검은색"
    );

    private final MyChildrenService myChildrenService;

    public MyChildrenController(MyChildrenService myChildrenService) {
        this.myChildrenService = myChildrenService;
    }

    @GetMapping("/parent/children")
    String myChildren(
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            model.addAttribute(
                    "children",
                    myChildrenService.findByParentId(principal.getUserId())
            );
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
        model.addAttribute("swimLevelLabels", SWIM_LEVEL_LABELS);
        return "child/parent/list";
    }
}
