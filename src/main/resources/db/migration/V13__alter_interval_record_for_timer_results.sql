-- Pre-launch replacement: legacy goals have no measured rounds to migrate.
DELETE FROM interval_record;
DELETE FROM interval_record_submission;

ALTER TABLE interval_record
    DROP CHECK chk_interval_record_stroke,
    DROP CHECK chk_interval_record_target_interval,
    DROP CHECK chk_interval_record_repetitions,
    DROP CHECK chk_interval_record_version,
    DROP COLUMN version,
    DROP COLUMN updated_at,
    CHANGE COLUMN planned_repetitions repetitions INT NOT NULL COMMENT '설정한 반복 횟수',
    MODIFY COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '학생별 인터벌 타이머 결과 식별자',
    MODIFY COLUMN stroke VARCHAR(30) NOT NULL COMMENT '네 영법, 개인혼영 및 자유형 발차기',
    MODIFY COLUMN created_by BIGINT NOT NULL COMMENT '결과를 저장한 강사 또는 관리자',
    ADD COLUMN client_session_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '세션 UUID, 학생별 결과 묶음',
    ADD COLUMN student_order INT NOT NULL COMMENT '세션의 학생 출발 순서, 0부터 시작',
    ADD COLUMN child_name VARCHAR(100) NOT NULL COMMENT '저장 당시 학생 이름',
    ADD COLUMN completed_at DATETIME(6) NOT NULL COMMENT '기기에서 세션을 종료한 시각, UTC',
    ADD COLUMN rounds_json LONGTEXT NOT NULL COMMENT '학생의 회차별 상태 및 측정 시간 스냅샷',
    ADD CONSTRAINT uk_interval_record_session_order UNIQUE (client_session_id, student_order),
    ADD CONSTRAINT uk_interval_record_session_child UNIQUE (client_session_id, child_id),
    ADD CONSTRAINT chk_interval_record_stroke
        CHECK (stroke IN ('FREESTYLE', 'BACKSTROKE', 'BREASTSTROKE', 'BUTTERFLY', 'IM', 'FREESTYLE_KICK')),
    ADD CONSTRAINT chk_interval_record_target_interval
        CHECK (target_interval_ms BETWEEN 1000 AND 3599000 AND MOD(target_interval_ms, 1000) = 0),
    ADD CONSTRAINT chk_interval_record_repetitions CHECK (repetitions BETWEEN 1 AND 20),
    ADD CONSTRAINT chk_interval_record_student_order CHECK (student_order BETWEEN 0 AND 999),
    ADD CONSTRAINT chk_interval_record_rounds CHECK (JSON_VALID(rounds_json)),
    DROP INDEX idx_interval_record_date_id,
    ADD INDEX idx_interval_record_session_date (student_order, performed_on, completed_at, id),
    COMMENT = '학생별 회차 기록을 세션 UUID로 묶는 인터벌 타이머 결과';

ALTER TABLE interval_record_submission
    MODIFY COLUMN token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '인터벌 타이머 세션 UUID',
    COMMENT = '세션 전체 저장의 원자성과 재시도 중복 방지를 위한 제출 영수증';
