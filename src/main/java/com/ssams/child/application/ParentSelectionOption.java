package com.ssams.child.application;

import com.ssams.account.domain.UserStatus;

import java.util.Objects;

public record ParentSelectionOption(
        Long id,
        String name,
        UserStatus status,
        String phone,
        String email
) {
    public ParentSelectionOption {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getLabel() {
        String contact = firstPresent(phone, email);
        if (contact == null) {
            return name + " · " + status + " · 계정 #" + id;
        }
        return name + " · " + status + " · " + contact + " · 계정 #" + id;
    }

    @Override
    public String toString() {
        return "ParentSelectionOption{id=" + id + ", personalData=[REDACTED], status="
                + status + '}';
    }

    private static String firstPresent(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        if (second != null && !second.isBlank()) {
            return second;
        }
        return null;
    }
}
