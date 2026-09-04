CREATE TABLE notice (
    id         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '공지 식별자',
    version    BIGINT       NOT NULL DEFAULT 0 COMMENT '동시 수정·삭제 검증용 버전',
    title      VARCHAR(100) NOT NULL COMMENT '앞뒤 공백을 제거한 필수 공지 제목',
    body       TEXT         NULL COMMENT '선택 공지 본문, 일반 텍스트 최대 10000자',
    audience   VARCHAR(30)  NOT NULL COMMENT '공개 범위, ALL 또는 SELECTED_CHILDREN',
    created_at DATETIME(6)  NOT NULL COMMENT '최초 게시 시각, UTC',
    updated_at DATETIME(6)  NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT chk_notice_version CHECK (
        version >= 0
    ),
    CONSTRAINT chk_notice_title CHECK (
        title = TRIM(title)
        AND CHAR_LENGTH(title) BETWEEN 1 AND 100
    ),
    CONSTRAINT chk_notice_body CHECK (
        body IS NULL
        OR CHAR_LENGTH(body) BETWEEN 1 AND 10000
    ),
    CONSTRAINT chk_notice_audience CHECK (
        audience IN ('ALL', 'SELECTED_CHILDREN')
    ),

    INDEX idx_notice_created_id (created_at, id),
    INDEX idx_notice_updated_id (updated_at, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '등록 즉시 게시되는 텍스트 공지';

CREATE TABLE notice_target_child (
    notice_id BIGINT NOT NULL COMMENT '공지 식별자',
    child_id  BIGINT NOT NULL COMMENT '선택 공개 대상 자녀 식별자',

    PRIMARY KEY (notice_id, child_id),
    CONSTRAINT fk_notice_target_notice
        FOREIGN KEY (notice_id) REFERENCES notice (id) ON DELETE CASCADE,
    CONSTRAINT fk_notice_target_child
        FOREIGN KEY (child_id) REFERENCES child (id) ON DELETE RESTRICT,

    INDEX idx_notice_target_child (child_id, notice_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '선택 공개 공지와 자녀 관계';
