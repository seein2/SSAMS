package com.ssams.child.application;

import com.ssams.account.domain.UserStatus;

import java.util.Objects;

public record ParentSelectionOption(
        Long id,
        String name,
        UserStatus status,
        String contact
) {
    public ParentSelectionOption {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }

    public Long getId() {
        return id;
    }

    @Override
    public String toString() {
        return "ParentSelectionOption{id=" + id + ", personalData=[REDACTED], status="
                + status + '}';
    }
}
