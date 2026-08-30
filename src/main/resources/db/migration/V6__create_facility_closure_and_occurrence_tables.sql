CREATE TABLE facility_closure (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    version            BIGINT       NOT NULL DEFAULT 0,
    source             VARCHAR(30)  NOT NULL,
    closure_date       DATE         NOT NULL,
    name               VARCHAR(100) NOT NULL,
    status             VARCHAR(30)  NOT NULL DEFAULT 'ACTIVE',
    official_synced_at DATETIME(6)  NULL COMMENT 'UTC instant of the latest official sync',
    created_at         DATETIME(6)  NOT NULL,
    updated_at         DATETIME(6)  NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT uk_facility_closure_source_date UNIQUE (source, closure_date),
    CONSTRAINT chk_facility_closure_source CHECK (
        source IN ('OFFICIAL', 'CUSTOM')
    ),
    CONSTRAINT chk_facility_closure_status CHECK (
        status IN ('ACTIVE', 'INACTIVE')
    ),
    CONSTRAINT chk_facility_closure_name CHECK (
        name = TRIM(name)
        AND CHAR_LENGTH(TRIM(name)) BETWEEN 1 AND 100
    ),
    CONSTRAINT chk_facility_closure_sync_source CHECK (
        (source = 'OFFICIAL' AND official_synced_at IS NOT NULL)
        OR (source = 'CUSTOM' AND official_synced_at IS NULL)
    ),

    INDEX idx_facility_closure_date_status_source (
        closure_date, status, source, id
    )
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE holiday_sync_state (
    sync_year         INT         NOT NULL,
    version           BIGINT      NOT NULL DEFAULT 0,
    last_attempt_at   DATETIME(6) NOT NULL COMMENT 'UTC instant',
    last_success_at   DATETIME(6) NULL COMMENT 'UTC instant',
    last_failure_code VARCHAR(50) NULL,
    created_at        DATETIME(6) NOT NULL,
    updated_at        DATETIME(6) NOT NULL,

    PRIMARY KEY (sync_year),
    CONSTRAINT chk_holiday_sync_state_year CHECK (
        sync_year BETWEEN 1900 AND 9999
    ),
    CONSTRAINT chk_holiday_sync_state_failure_code CHECK (
        last_failure_code IS NULL
        OR last_failure_code IN (
            'CONFIG_MISSING',
            'NETWORK_ERROR',
            'HTTP_ERROR',
            'REMOTE_ERROR',
            'INVALID_RESPONSE',
            'INCOMPLETE_RESPONSE',
            'STORAGE_ERROR',
            'UNEXPECTED_ERROR'
        )
    )
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE recurring_lesson_occurrence (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    version             BIGINT      NOT NULL DEFAULT 0,
    recurring_lesson_id BIGINT      NOT NULL,
    lesson_date         DATE        NOT NULL,
    status              VARCHAR(30) NOT NULL DEFAULT 'NORMAL',
    changed_start_time  TIME(6)     NULL,
    created_at          DATETIME(6) NOT NULL,
    updated_at          DATETIME(6) NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT uk_recurring_lesson_occurrence_lesson_date
        UNIQUE (recurring_lesson_id, lesson_date),
    CONSTRAINT fk_recurring_lesson_occurrence_lesson
        FOREIGN KEY (recurring_lesson_id) REFERENCES recurring_lesson (id)
        ON DELETE RESTRICT,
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

    INDEX idx_recurring_lesson_occurrence_date (
        lesson_date, status, recurring_lesson_id, id
    )
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;
