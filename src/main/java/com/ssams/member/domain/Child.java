package com.ssams.member.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Id;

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
    @Column(name = "gender", nullable = true, length = 20)
    private Gender gender;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "swim_level", nullable = false, length = 20)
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
        Child child = new Child();
        child.parent = Objects.requireNonNull(parent);
        child.name = Objects.requireNonNull(name);
        child.swimLevel = SwimLevel.UNASSESSED;
        child.status = ChildStatus.ACTIVE;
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
}
