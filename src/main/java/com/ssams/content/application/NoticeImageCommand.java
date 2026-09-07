package com.ssams.content.application;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record NoticeImageCommand(List<byte[]> uploads, List<String> order) {

    public NoticeImageCommand {
        uploads = uploads == null ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(uploads));
        order = order == null ? null
                : Collections.unmodifiableList(new ArrayList<>(order));
    }

    public static NoticeImageCommand unchanged() {
        return new NoticeImageCommand(List.of(), null);
    }

    @Override
    public String toString() {
        return "NoticeImageCommand{images=[REDACTED]}";
    }
}
