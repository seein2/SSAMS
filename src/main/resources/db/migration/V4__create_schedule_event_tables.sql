CREATE TABLE schedule_event (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '단일 일정 식별자',
    version      BIGINT       NOT NULL DEFAULT 0 COMMENT '낙관적 잠금을 위한 버전',
    title        VARCHAR(100) NOT NULL COMMENT '일정 제목, 앞뒤 공백 없이 1자 이상 100자 이하',
    target_scope VARCHAR(30)  NOT NULL COMMENT '일정 대상 범위, ALL 또는 SELECTED',
    start_at     DATETIME(6)  NOT NULL COMMENT '일정 시작 시각, UTC',
    status       VARCHAR(30)  NOT NULL DEFAULT 'ACTIVE' COMMENT '일정 상태, ACTIVE·HIDDEN 중 하나',
    created_at   DATETIME(6)  NOT NULL COMMENT '생성 시각, UTC',
    updated_at   DATETIME(6)  NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT chk_schedule_event_target_scope CHECK (
        target_scope IN ('ALL', 'SELECTED')
    ),
    CONSTRAINT chk_schedule_event_status CHECK (
        status IN ('ACTIVE', 'HIDDEN')
    ),
    CONSTRAINT chk_schedule_event_title CHECK (
        title = TRIM(title)
        AND CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 100
    ),

    INDEX idx_schedule_event_status_start_at (status, start_at, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '지정 시각에 열리는 단일 일정';

CREATE TABLE schedule_event_target (
    event_id BIGINT NOT NULL COMMENT '단일 일정 식별자',
    child_id BIGINT NOT NULL COMMENT '일정 대상 학생 식별자',

    PRIMARY KEY (event_id, child_id),
    CONSTRAINT fk_schedule_event_target_event
        FOREIGN KEY (event_id) REFERENCES schedule_event (id) ON DELETE RESTRICT,
    CONSTRAINT fk_schedule_event_target_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,

    INDEX idx_schedule_event_target_child (child_id, event_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '선택 대상 단일 일정에 포함된 학생';
