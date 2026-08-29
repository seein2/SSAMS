CREATE TABLE schedule_event (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    version      BIGINT       NOT NULL DEFAULT 0,
    event_type   VARCHAR(30)  NOT NULL,
    title        VARCHAR(100) NULL,
    target_scope VARCHAR(30)  NOT NULL,
    start_at     DATETIME(6)  NOT NULL COMMENT 'UTC instant',
    status       VARCHAR(30)  NOT NULL DEFAULT 'ACTIVE',
    created_at   DATETIME(6)  NOT NULL,
    updated_at   DATETIME(6)  NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT chk_schedule_event_type CHECK (
        event_type IN ('COMPETITION', 'MAKEUP', 'OTHER')
    ),
    CONSTRAINT chk_schedule_event_target_scope CHECK (
        target_scope IN ('ALL', 'SELECTED')
    ),
    CONSTRAINT chk_schedule_event_status CHECK (
        status IN ('ACTIVE', 'HIDDEN')
    ),
    CONSTRAINT chk_schedule_event_title CHECK (
        event_type NOT IN ('COMPETITION', 'MAKEUP', 'OTHER')
        OR
        (
            event_type = 'OTHER'
            AND title IS NOT NULL
            AND title = TRIM(title)
            AND CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 100
        )
        OR
        (
            event_type IN ('COMPETITION', 'MAKEUP')
            AND title IS NULL
        )
    ),

    INDEX idx_schedule_event_status_start_at (status, start_at, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE schedule_event_target (
    event_id BIGINT NOT NULL,
    child_id BIGINT NOT NULL,

    PRIMARY KEY (event_id, child_id),
    CONSTRAINT fk_schedule_event_target_event
        FOREIGN KEY (event_id) REFERENCES schedule_event (id) ON DELETE RESTRICT,
    CONSTRAINT fk_schedule_event_target_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,

    INDEX idx_schedule_event_target_child (child_id, event_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;
