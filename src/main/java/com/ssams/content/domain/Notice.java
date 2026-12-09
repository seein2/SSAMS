package com.ssams.content.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(name = "notice", indexes = {
        @Index(name = "idx_notice_created_id", columnList = "created_at, id"),
        @Index(name = "idx_notice_updated_id", columnList = "updated_at, id")
})
public class Notice extends BaseTimeEntity {

    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_BODY_LENGTH = 10_000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Audience audience;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
            name = "notice_target_child",
            joinColumns = @JoinColumn(
                    name = "notice_id",
                    nullable = false,
                    foreignKey = @ForeignKey(name = "fk_notice_target_notice")
            )
    )
    @Column(name = "child_id", nullable = false)
    private Set<Long> targetChildIds = new LinkedHashSet<>();

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
            name = "notice_image",
            joinColumns = @JoinColumn(name = "notice_id", nullable = false,
                    foreignKey = @ForeignKey(name = "fk_notice_image_notice"))
    )
    private Set<NoticeImage> images = new LinkedHashSet<>();

    @Column(name = "image_count", nullable = false)
    private int imageCount;

    @Column(name = "show_as_new", nullable = false, updatable = false)
    private boolean showAsNew;

    protected Notice() {
    }

    public static Notice publish(
            String title,
            String body,
            Audience audience,
            Collection<Long> targetChildIds
    ) {
        Notice notice = new Notice();
        notice.revise(title, body, audience, targetChildIds);
        notice.showAsNew = true;
        return notice;
    }

    public void revise(
            String title,
            String body,
            Audience audience,
            Collection<Long> targetChildIds
    ) {
        Audience requiredAudience = Objects.requireNonNull(
                audience,
                "audience must not be null"
        );
        LinkedHashSet<Long> requiredTargets = requireTargets(
                requiredAudience,
                targetChildIds
        );

        this.title = normalizeTitle(title);
        this.body = normalizeBody(body);
        this.audience = requiredAudience;
        this.targetChildIds.clear();
        this.targetChildIds.addAll(requiredTargets);
    }

    public Long getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public String getTitle() {
        return title;
    }

    public String getBody() {
        return body;
    }

    public Audience getAudience() {
        return audience;
    }

    public Set<Long> getTargetChildIds() {
        return Set.copyOf(targetChildIds);
    }

    public List<NoticeImage> getImages() {
        return images.stream().sorted(Comparator.comparingInt(NoticeImage::getDisplayOrder)).toList();
    }

    public int getImageCount() {
        return imageCount;
    }

    public boolean showsAsNew() {
        return showAsNew;
    }

    public void replaceImages(List<NoticeImage> orderedImages) {
        if (orderedImages == null || orderedImages.size() > 5
                || orderedImages.stream().anyMatch(Objects::isNull)
                || orderedImages.stream().map(NoticeImage::getId).distinct().count() != orderedImages.size()) {
            throw new IllegalArgumentException("invalid notice images");
        }
        LinkedHashSet<NoticeImage> replacements = new LinkedHashSet<>();
        for (int index = 0; index < orderedImages.size(); index++) {
            replacements.add(orderedImages.get(index).atPosition(index));
        }
        images.clear();
        images.addAll(replacements);
        imageCount = images.size();
    }

    @Override
    public String toString() {
        return "Notice{id=" + id + ", content=[REDACTED], audience=" + audience
                + ", targets=[REDACTED]}";
    }

    private static String normalizeTitle(String title) {
        String normalized = Objects.requireNonNull(
                title,
                "title must not be null"
        ).strip();
        if (normalized.isEmpty() || normalized.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("title length is invalid");
        }
        return normalized;
    }

    private static String normalizeBody(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        if (body.length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("body length is invalid");
        }
        return body;
    }

    private static LinkedHashSet<Long> requireTargets(
            Audience audience,
            Collection<Long> targetChildIds
    ) {
        Objects.requireNonNull(targetChildIds, "targetChildIds must not be null");
        LinkedHashSet<Long> targets = new LinkedHashSet<>(targetChildIds);
        if (targets.size() != targetChildIds.size()
                || targets.contains(null)
                || targets.stream().anyMatch(id -> id <= 0)) {
            throw new IllegalArgumentException("target child id is invalid");
        }
        if (audience == Audience.ALL && !targets.isEmpty()) {
            throw new IllegalArgumentException("ALL notice must not have targets");
        }
        if (audience == Audience.SELECTED_CHILDREN && targets.isEmpty()) {
            throw new IllegalArgumentException(
                    "SELECTED_CHILDREN notice must have a target"
            );
        }
        return targets;
    }

    public enum Audience {
        ALL,
        SELECTED_CHILDREN
    }
}
