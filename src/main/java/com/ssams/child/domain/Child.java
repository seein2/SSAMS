package com.ssams.child.domain;

import com.ssams.account.domain.AppUser;
import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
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
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(
        name = "child",
        indexes = @Index(
                name = "idx_child_parent_status",
                columnList = "parent_id, status"
        )
)
public class Child extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "parent_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_child_parent")
    )
    private AppUser parent;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "gender", nullable = true, length = 30)
    private Gender gender;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "swim_level", nullable = false, length = 30)
    private SwimLevel swimLevel = SwimLevel.UNASSESSED;

    @Column(name = "health_note", nullable = true, length = 1000)
    private String healthNote;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private ChildStatus status = ChildStatus.ACTIVE;

    protected Child() {
    }

    public static Child create(AppUser parent, String name) {
        return create(parent, name, ChildStatus.ACTIVE, SwimLevel.UNASSESSED);
    }

    public static Child create(
            AppUser parent,
            String name,
            ChildStatus status,
            SwimLevel swimLevel
    ) {
        Child child = new Child();
        child.parent = requireEligibleParent(parent);
        child.name = requireName(name);
        child.swimLevel = Objects.requireNonNullElse(swimLevel, SwimLevel.UNASSESSED);
        child.status = Objects.requireNonNullElse(status, ChildStatus.ACTIVE);
        return child;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public AppUser getParent() {
        return parent;
    }

    public SwimLevel getSwimLevel() {
        return swimLevel;
    }

    public String getHealthNote() {
        return healthNote;
    }

    public void changeHealthNote(String healthNote) {
        if (healthNote != null && healthNote.length() > 1000) {
            throw new IllegalArgumentException("health note length is invalid");
        }
        this.healthNote = healthNote == null || healthNote.isBlank() ? null : healthNote.strip();
    }

    public ChildStatus getStatus() {
        return status;
    }

    public void changeBasicInformation(
            String name,
            ChildStatus status,
            SwimLevel swimLevel
    ) {
        String requiredName = requireName(name);
        ChildStatus requiredStatus = Objects.requireNonNull(
                status,
                "status must not be null"
        );
        SwimLevel requiredSwimLevel = Objects.requireNonNull(
                swimLevel,
                "swimLevel must not be null"
        );

        this.name = requiredName;
        this.status = requiredStatus;
        this.swimLevel = requiredSwimLevel;
    }

    private static AppUser requireEligibleParent(AppUser parent) {
        AppUser requiredParent = Objects.requireNonNull(parent, "parent must not be null");
        if (!requiredParent.isEligibleRepresentativeParent()) {
            throw new IllegalArgumentException("parent is not eligible");
        }
        return requiredParent;
    }

    private static String requireName(String name) {
        Objects.requireNonNull(name, "name must not be null");
        String normalized = name.strip();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new IllegalArgumentException("name length is invalid");
        }
        return normalized;
    }
}
