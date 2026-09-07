package com.ssams.content.web.admin;

import com.ssams.content.application.AdminNoticeService.AdminDetail;
import com.ssams.content.application.NoticeCommand;
import com.ssams.content.domain.Notice;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.List;

public final class NoticeForm {

    @NotBlank(message = "{validation.notice.title.required}")
    @Size(max = 100, message = "{validation.notice.title.size}")
    private String title;

    @Size(max = 10_000, message = "{validation.notice.body.size}")
    private String body;

    @NotNull(message = "{validation.notice.audience.required}")
    private Notice.Audience audience;

    private List<@NotNull(message = "{validation.notice.targets.invalid}")
            @Positive(message = "{validation.notice.targets.invalid}") Long>
            selectedChildIds = new ArrayList<>();

    @PositiveOrZero(message = "{validation.notice.version.invalid}")
    private Long expectedVersion;

    private boolean expansionConfirmed;

    private List<String> imageOrder = new ArrayList<>();

    private boolean imageOrderPresent;

    static NoticeForm from(AdminDetail notice) {
        NoticeForm form = new NoticeForm();
        form.title = notice.title();
        form.body = notice.body();
        form.audience = notice.audience();
        form.selectedChildIds = notice.selectedTargets().stream()
                .map(target -> target.childId())
                .toList();
        form.expectedVersion = notice.version();
        form.imageOrder = notice.images().stream()
                .map(image -> "existing:" + image.id())
                .toList();
        form.imageOrderPresent = true;
        return form;
    }

    NoticeCommand toCommand() {
        return new NoticeCommand(
                normalizedTitle(),
                normalizedBody(),
                audience,
                selectedChildIds == null ? List.of() : List.copyOf(selectedChildIds),
                expansionConfirmed
        );
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public Notice.Audience getAudience() {
        return audience;
    }

    public void setAudience(Notice.Audience audience) {
        this.audience = audience;
    }

    public List<Long> getSelectedChildIds() {
        return selectedChildIds;
    }

    public void setSelectedChildIds(List<Long> selectedChildIds) {
        this.selectedChildIds = selectedChildIds == null
                ? new ArrayList<>()
                : new ArrayList<>(selectedChildIds);
    }

    public Long getExpectedVersion() {
        return expectedVersion;
    }

    public void setExpectedVersion(Long expectedVersion) {
        this.expectedVersion = expectedVersion;
    }

    public boolean isExpansionConfirmed() {
        return expansionConfirmed;
    }

    public void setExpansionConfirmed(boolean expansionConfirmed) {
        this.expansionConfirmed = expansionConfirmed;
    }

    public List<String> getImageOrder() {
        return imageOrder;
    }

    public void setImageOrder(List<String> imageOrder) {
        this.imageOrder = imageOrder == null
                ? new ArrayList<>()
                : new ArrayList<>(imageOrder);
    }

    public boolean isImageOrderPresent() {
        return imageOrderPresent;
    }

    public void setImageOrderPresent(boolean imageOrderPresent) {
        this.imageOrderPresent = imageOrderPresent;
    }

    @Override
    public String toString() {
        return "NoticeForm{content=[REDACTED], audience=" + audience
                + ", targets=[REDACTED], expectedVersion=" + expectedVersion
                + ", expansionConfirmed=" + expansionConfirmed + '}';
    }

    private String normalizedTitle() {
        return title == null ? null : title.strip();
    }

    private String normalizedBody() {
        return body == null || body.isBlank() ? null : body;
    }
}
