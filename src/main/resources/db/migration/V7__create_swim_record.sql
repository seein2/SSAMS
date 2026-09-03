CREATE TABLE swim_record (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '메인 수영 기록 식별자',
    child_id    BIGINT      NOT NULL COMMENT '기록 대상 학생',
    measured_on DATE        NOT NULL COMMENT '측정일, Asia/Seoul 업무 날짜',
    stroke      VARCHAR(30) NOT NULL COMMENT '자유형, 배영, 평영, 접영',
    distance_m  INT         NOT NULL COMMENT '측정 거리, 미터',
    elapsed_ms  INT         NOT NULL COMMENT '측정 시간, 10ms 정밀도',
    created_by  BIGINT      NOT NULL COMMENT '최초 입력자, 수정 시 유지',
    version     BIGINT      NOT NULL DEFAULT 0 COMMENT '동시 편집 검증용 버전',
    created_at  DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at  DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT uk_swim_record_child_date_event
        UNIQUE (child_id, measured_on, stroke, distance_m),
    CONSTRAINT fk_swim_record_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,
    CONSTRAINT fk_swim_record_creator
        FOREIGN KEY (created_by) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_swim_record_stroke
        CHECK (stroke IN ('FREESTYLE', 'BACKSTROKE', 'BREASTSTROKE', 'BUTTERFLY')),
    CONSTRAINT chk_swim_record_distance
        CHECK (distance_m IN (25, 50, 100, 200)),
    CONSTRAINT chk_swim_record_elapsed
        CHECK (elapsed_ms > 0 AND MOD(elapsed_ms, 10) = 0),
    CONSTRAINT chk_swim_record_version
        CHECK (version >= 0),

    INDEX idx_swim_record_child_event_time (child_id, stroke, distance_m, elapsed_ms),
    INDEX idx_swim_record_date_id (measured_on, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '학생별 날짜·영법·거리당 한 건의 메인 수영 기록';
