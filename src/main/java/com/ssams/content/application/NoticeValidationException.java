package com.ssams.content.application;

import java.util.Objects;

public final class NoticeValidationException extends RuntimeException {

    private final Reason reason;

    public NoticeValidationException(Reason reason) {
        this.reason = Objects.requireNonNull(reason, "reason must not be null");
    }

    public Reason getReason() {
        return reason;
    }

    public enum Reason {
        INVALID_NOTICE,
        INVALID_TARGETS,
        EXPANSION_CONFIRMATION_REQUIRED,
        STALE_NOTICE,
        INVALID_PAGE,
        INVALID_IMAGES,
        IMAGE_STORAGE_FAILED
    }
}
