CREATE TABLE facility_closure (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '시설 휴관일 식별자',
    version            BIGINT       NOT NULL DEFAULT 0 COMMENT '낙관적 잠금을 위한 버전',
    source             VARCHAR(30)  NOT NULL COMMENT '휴관일 출처, OFFICIAL 또는 CUSTOM',
    closure_date       DATE         NOT NULL COMMENT '시설을 운영하지 않는 날짜',
    name               VARCHAR(100) NOT NULL COMMENT '휴관 사유 명칭, 앞뒤 공백 없이 1자 이상 100자 이하',
    status             VARCHAR(30)  NOT NULL DEFAULT 'ACTIVE' COMMENT '휴관일 상태, ACTIVE 또는 INACTIVE',
    official_synced_at DATETIME(6)  NULL COMMENT '공식 공휴일의 마지막 동기화 시각, 자체 휴관일은 NULL, UTC',
    created_at         DATETIME(6)  NOT NULL COMMENT '생성 시각, UTC',
    updated_at         DATETIME(6)  NOT NULL COMMENT '마지막 수정 시각, UTC',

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

    INDEX idx_facility_closure_date_status_source
        (closure_date, status, source, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '공식 공휴일 또는 관리자가 등록한 시설 휴관일';

CREATE TABLE holiday_sync_state (
    sync_year         INT         NOT NULL COMMENT '동기화 대상 연도, 1900 이상 9999 이하',
    version           BIGINT      NOT NULL DEFAULT 0 COMMENT '낙관적 잠금을 위한 버전',
    last_attempt_at   DATETIME(6) NOT NULL COMMENT '마지막 동기화 시도 시각, UTC',
    last_success_at   DATETIME(6) NULL COMMENT '마지막 동기화 성공 시각, 성공 이력이 없으면 NULL, UTC',
    last_failure_code VARCHAR(50) NULL COMMENT '마지막 동기화 실패 코드, 마지막 시도가 성공했으면 NULL',
    created_at        DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at        DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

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
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '연도별 공식 공휴일 동기화 상태';
