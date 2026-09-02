ALTER TABLE recurring_lesson_occurrence
    ADD COLUMN attendance_revision BIGINT NOT NULL DEFAULT 0
        COMMENT '출석부 낙관적 잠금용 리비전'
        AFTER changed_start_time,
    ADD CONSTRAINT chk_recurring_lesson_occurrence_attendance_revision
        CHECK (attendance_revision >= 0);

CREATE TABLE recurring_lesson_attendance (
    id                              BIGINT      NOT NULL AUTO_INCREMENT COMMENT '정규수업 출석 식별자',
    recurring_lesson_occurrence_id  BIGINT      NOT NULL COMMENT '실제 정규수업 회차 식별자',
    child_id                        BIGINT      NOT NULL COMMENT '출석 대상 학생 식별자',
    status                          VARCHAR(30) NOT NULL COMMENT '출석 상태, PRESENT 또는 ABSENT',
    created_at                      DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at                      DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT uk_recurring_lesson_attendance_occurrence_child
        UNIQUE (recurring_lesson_occurrence_id, child_id),
    CONSTRAINT fk_recurring_lesson_attendance_occurrence
        FOREIGN KEY (recurring_lesson_occurrence_id)
            REFERENCES recurring_lesson_occurrence (id) ON DELETE RESTRICT,
    CONSTRAINT fk_recurring_lesson_attendance_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,
    CONSTRAINT chk_recurring_lesson_attendance_status
        CHECK (status IN ('PRESENT', 'ABSENT')),

    INDEX idx_recurring_lesson_attendance_child_occurrence
        (child_id, recurring_lesson_occurrence_id, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '반복 정규수업 실제 회차별 학생 출석';
