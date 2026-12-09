ALTER TABLE notice
    ADD COLUMN show_as_new BOOLEAN NOT NULL DEFAULT FALSE COMMENT '새 공지 표시 대상';

CREATE TABLE parent_notice_read (
    parent_id BIGINT      NOT NULL COMMENT '공지를 읽은 학부모 계정',
    notice_id BIGINT      NOT NULL COMMENT '읽은 공지',
    read_at   DATETIME(6) NOT NULL COMMENT '처음 읽은 시각, UTC',

    PRIMARY KEY (parent_id, notice_id),
    CONSTRAINT fk_parent_notice_read_parent FOREIGN KEY (parent_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT fk_parent_notice_read_notice FOREIGN KEY (notice_id) REFERENCES notice (id) ON DELETE CASCADE,
    INDEX idx_parent_notice_read_notice (notice_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '학부모별 공지 읽음 기록';
