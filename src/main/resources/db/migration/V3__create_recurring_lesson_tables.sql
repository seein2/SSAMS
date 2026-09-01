CREATE TABLE recurring_lesson (
    id         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '반복 수업 식별자',
    start_date DATE        NOT NULL COMMENT '수업 운영 시작일, 당일 포함',
    end_date   DATE        NULL COMMENT '마지막 운영일, 당일 포함이며 진행 중이면 NULL',
    start_time TIME(6)     NOT NULL COMMENT '반복 수업 시작 시각',
    created_at DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT chk_recurring_lesson_date_range
        CHECK (end_date IS NULL OR start_date <= end_date),

    INDEX idx_recurring_lesson_period (start_date, end_date, id),
    INDEX idx_recurring_lesson_time_period (start_time, start_date, end_date, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '요일과 시작 시각에 따라 반복되는 수업 규칙';

CREATE TABLE recurring_lesson_weekday (
    recurring_lesson_id BIGINT      NOT NULL COMMENT '반복 수업 식별자',
    weekday             VARCHAR(10) NOT NULL COMMENT '수업 요일, MONDAY부터 SUNDAY 중 하나',

    PRIMARY KEY (recurring_lesson_id, weekday),
    CONSTRAINT fk_recurring_lesson_weekday_lesson
        FOREIGN KEY (recurring_lesson_id) REFERENCES recurring_lesson (id) ON DELETE RESTRICT,

    INDEX idx_recurring_lesson_weekday_lookup (weekday, recurring_lesson_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '반복 수업이 열리는 요일';

CREATE TABLE recurring_lesson_participation (
    id                  BIGINT      NOT NULL AUTO_INCREMENT COMMENT '반복 수업 참여 식별자',
    recurring_lesson_id BIGINT      NOT NULL COMMENT '참여 대상 반복 수업 식별자',
    child_id            BIGINT      NOT NULL COMMENT '수업에 참여하는 학생 식별자',
    start_date          DATE        NOT NULL COMMENT '수강 시작일, 당일 포함',
    end_date            DATE        NULL COMMENT '마지막 수강일, 당일 포함이며 수강 중이면 NULL',
    created_at          DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at          DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT fk_recurring_lesson_participation_lesson
        FOREIGN KEY (recurring_lesson_id) REFERENCES recurring_lesson (id) ON DELETE RESTRICT,
    CONSTRAINT fk_recurring_lesson_participation_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,
    CONSTRAINT chk_recurring_lesson_participation_date_range
        CHECK (end_date IS NULL OR start_date <= end_date),

    INDEX idx_lesson_participation_lesson_child_period
        (recurring_lesson_id, child_id, start_date, end_date),
    INDEX idx_lesson_participation_child_period
        (child_id, start_date, end_date, recurring_lesson_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '학생의 반복 수업 참여 기간';

CREATE TABLE recurring_lesson_occurrence (
    id                  BIGINT      NOT NULL AUTO_INCREMENT COMMENT '반복 수업 개별 회차 예외 식별자',
    version             BIGINT      NOT NULL DEFAULT 0 COMMENT '낙관적 잠금을 위한 버전',
    recurring_lesson_id BIGINT      NOT NULL COMMENT '원본 반복 수업 식별자',
    lesson_date         DATE        NOT NULL COMMENT '예외를 적용할 수업 날짜',
    status              VARCHAR(30) NOT NULL DEFAULT 'NORMAL' COMMENT '회차 상태, NORMAL·CANCELLED·TIME_CHANGED 중 하나',
    changed_start_time  TIME(6)     NULL COMMENT 'TIME_CHANGED 회차의 변경 시작 시각, 그 외에는 NULL',
    created_at          DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at          DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT uk_recurring_lesson_occurrence_lesson_date
        UNIQUE (recurring_lesson_id, lesson_date),
    CONSTRAINT fk_recurring_lesson_occurrence_lesson
        FOREIGN KEY (recurring_lesson_id) REFERENCES recurring_lesson (id) ON DELETE RESTRICT,
    CONSTRAINT chk_recurring_lesson_occurrence_status CHECK (
        status IN ('NORMAL', 'CANCELLED', 'TIME_CHANGED')
    ),
    CONSTRAINT chk_recurring_lesson_occurrence_changed_time CHECK (
        (
            status IN ('NORMAL', 'CANCELLED')
            AND changed_start_time IS NULL
        )
        OR
        (
            status = 'TIME_CHANGED'
            AND changed_start_time IS NOT NULL
        )
    ),

    INDEX idx_recurring_lesson_occurrence_date
        (lesson_date, status, recurring_lesson_id, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '반복 수업 특정 회차의 취소 또는 시간 변경';

CREATE TABLE recurring_lesson_conflict_guard (
    guard_id TINYINT NOT NULL COMMENT '단일 잠금 행 식별자, 항상 1',

    PRIMARY KEY (guard_id),
    CONSTRAINT chk_recurring_lesson_conflict_guard_singleton
        CHECK (guard_id = 1)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '반복 수업 시간대 중복 검사를 직렬화하는 단일 잠금 행';

INSERT INTO recurring_lesson_conflict_guard (guard_id) VALUES (1);
