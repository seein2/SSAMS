CREATE TABLE recurring_lesson (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    start_date  DATE        NOT NULL,
    end_date    DATE        NULL,
    start_time  TIME(6)     NOT NULL,
    successor_id BIGINT     NULL COMMENT '수정 후 이어지는 새로운 반복 수업 규칙 ID',
    created_at  DATETIME(6) NOT NULL,
    updated_at  DATETIME(6) NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT uk_recurring_lesson_successor UNIQUE (successor_id),
    CONSTRAINT fk_recurring_lesson_successor
        FOREIGN KEY (successor_id) REFERENCES recurring_lesson (id) ON DELETE RESTRICT,
    CONSTRAINT chk_recurring_lesson_date_range
        CHECK (end_date IS NULL OR start_date <= end_date),

    INDEX idx_recurring_lesson_period (start_date, end_date, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE recurring_lesson_weekday (
    recurring_lesson_id BIGINT      NOT NULL,
    weekday             VARCHAR(10) NOT NULL,

    PRIMARY KEY (recurring_lesson_id, weekday),
    CONSTRAINT fk_recurring_lesson_weekday_lesson
        FOREIGN KEY (recurring_lesson_id) REFERENCES recurring_lesson (id) ON DELETE RESTRICT
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE recurring_lesson_participation (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    recurring_lesson_id BIGINT      NOT NULL,
    child_id            BIGINT      NOT NULL,
    start_date          DATE        NOT NULL,
    end_date            DATE        NULL,
    created_at          DATETIME(6) NOT NULL,
    updated_at          DATETIME(6) NOT NULL,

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
    COLLATE = utf8mb4_0900_ai_ci;
