CREATE TABLE recurring_lesson_conflict_guard (
    guard_id TINYINT NOT NULL,

    PRIMARY KEY (guard_id),
    CONSTRAINT chk_recurring_lesson_conflict_guard_singleton
        CHECK (guard_id = 1)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

INSERT INTO recurring_lesson_conflict_guard (guard_id) VALUES (1);

CREATE INDEX idx_recurring_lesson_time_period
    ON recurring_lesson (start_time, start_date, end_date, id);

CREATE INDEX idx_recurring_lesson_weekday_lookup
    ON recurring_lesson_weekday (weekday, recurring_lesson_id);
