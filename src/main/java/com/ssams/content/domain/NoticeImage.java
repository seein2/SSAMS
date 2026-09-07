package com.ssams.content.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.util.Objects;
import java.util.UUID;

@Embeddable
public class NoticeImage {

    @Column(name = "image_id", nullable = false, length = 36)
    private String id;

    @Column(name = "storage_key", nullable = false, length = 50)
    private String storageKey;

    @Column(nullable = false, length = 10)
    private String format;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(nullable = false)
    private int width;

    @Column(nullable = false)
    private int height;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    protected NoticeImage() {
    }

    public static NoticeImage create(
            String storageKey, String format, long sizeBytes,
            int width, int height, int displayOrder
    ) {
        return new NoticeImage(UUID.randomUUID().toString(), storageKey, format,
                sizeBytes, width, height, displayOrder);
    }

    private NoticeImage(
            String id, String storageKey, String format, long sizeBytes,
            int width, int height, int displayOrder
    ) {
        this.id = Objects.requireNonNull(id);
        this.storageKey = Objects.requireNonNull(storageKey);
        if (!"image/jpeg".equals(format) && !"image/png".equals(format)
                || sizeBytes <= 0 || width < 1 || height < 1
                || width > 2048 || height > 2048 || displayOrder < 0 || displayOrder > 4) {
            throw new IllegalArgumentException("invalid notice image");
        }
        this.format = format;
        this.sizeBytes = sizeBytes;
        this.width = width;
        this.height = height;
        this.displayOrder = displayOrder;
    }

    public NoticeImage atPosition(int position) {
        return new NoticeImage(id, storageKey, format, sizeBytes, width, height, position);
    }

    public String getId() { return id; }
    public String getStorageKey() { return storageKey; }
    public String getFormat() { return format; }
    public long getSizeBytes() { return sizeBytes; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getDisplayOrder() { return displayOrder; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof NoticeImage image)) return false;
        return displayOrder == image.displayOrder && id.equals(image.id)
                && storageKey.equals(image.storageKey) && format.equals(image.format)
                && sizeBytes == image.sizeBytes && width == image.width && height == image.height;
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, storageKey, format, sizeBytes, width, height, displayOrder);
    }

    @Override
    public String toString() {
        return "NoticeImage{content=[REDACTED], displayOrder=" + displayOrder + '}';
    }
}
