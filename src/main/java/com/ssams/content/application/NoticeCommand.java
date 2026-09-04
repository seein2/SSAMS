package com.ssams.content.application;

import com.ssams.content.domain.Notice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record NoticeCommand(
        String title,
        String body,
        Notice.Audience audience,
        List<Long> targetChildIds,
        boolean expansionConfirmed
) {

    public NoticeCommand {
        targetChildIds = targetChildIds == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(targetChildIds));
    }

    @Override
    public String toString() {
        return "NoticeCommand{content=[REDACTED], audience=" + audience
                + ", targets=[REDACTED], expansionConfirmed=" + expansionConfirmed + '}';
    }
}
