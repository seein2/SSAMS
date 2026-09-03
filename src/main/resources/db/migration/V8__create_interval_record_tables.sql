CREATE TABLE interval_record (
    id                  BIGINT      NOT NULL AUTO_INCREMENT COMMENT '인터벌 목표 기록 식별자',
    child_id            BIGINT      NOT NULL COMMENT '기록 대상 학생',
    performed_on        DATE        NOT NULL COMMENT '수행일, Asia/Seoul 업무 날짜',
    stroke              VARCHAR(30) NOT NULL COMMENT '네 영법과 각 영법의 발차기',
    distance_m          INT         NOT NULL COMMENT '훈련 거리, 미터',
    target_interval_ms  INT         NOT NULL COMMENT '목표 출발 간격, 양수 1000ms 단위',
    planned_repetitions INT         NOT NULL COMMENT '양의 정수 계획 횟수',
    created_by          BIGINT      NOT NULL COMMENT '최초 입력자, 수정 시 유지',
    version             BIGINT      NOT NULL DEFAULT 0 COMMENT '동시 편집 검증용 버전',
    created_at          DATETIME(6) NOT NULL COMMENT '생성 시각, UTC',
    updated_at          DATETIME(6) NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT fk_interval_record_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,
    CONSTRAINT fk_interval_record_creator
        FOREIGN KEY (created_by) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_interval_record_stroke
        CHECK (stroke IN ('FREESTYLE_KICK', 'BACKSTROKE_KICK', 'BREASTSTROKE_KICK', 'BUTTERFLY_KICK',
                          'FREESTYLE', 'BACKSTROKE', 'BREASTSTROKE', 'BUTTERFLY')),
    CONSTRAINT chk_interval_record_distance
        CHECK (distance_m IN (25, 50, 100, 200)),
    CONSTRAINT chk_interval_record_target_interval
        CHECK (target_interval_ms > 0 AND MOD(target_interval_ms, 1000) = 0),
    CONSTRAINT chk_interval_record_repetitions
        CHECK (planned_repetitions > 0),
    CONSTRAINT chk_interval_record_version
        CHECK (version >= 0),

    INDEX idx_interval_record_child_date_id (child_id, performed_on, id),
    INDEX idx_interval_record_date_id (performed_on, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '동일 훈련 조건의 복수 기록을 허용하는 독립적인 학생별 인터벌 목표';

CREATE TABLE interval_record_submission (
    token        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '일괄 등록 제출 UUID',
    actor_id     BIGINT NOT NULL COMMENT '인증된 제출 사용자',
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '정규화된 요청의 SHA-256',
    completed    BOOLEAN NOT NULL DEFAULT FALSE COMMENT '같은 트랜잭션에서 등록 완료 여부',
    created_at   DATETIME(6) NOT NULL COMMENT '제출 수신 시각, UTC',

    PRIMARY KEY (token),
    CONSTRAINT fk_interval_submission_actor
        FOREIGN KEY (actor_id) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_interval_submission_completed
        CHECK (completed IN (FALSE, TRUE))
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '동일 제출 재전송을 막는 기술용 영수증, 기록 또는 훈련 그룹과 무관';
