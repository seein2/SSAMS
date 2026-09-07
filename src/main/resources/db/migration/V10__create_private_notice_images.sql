ALTER TABLE notice
    ADD COLUMN image_count INT NOT NULL DEFAULT 0 COMMENT '첨부 사진 수, 목록 조회용' AFTER updated_at,
    ADD CONSTRAINT chk_notice_image_count CHECK (image_count BETWEEN 0 AND 5);

CREATE TABLE notice_image (
    image_id      VARCHAR(36) NOT NULL COMMENT '파일 저장 키와 독립된 공개 이미지 식별자',
    notice_id     BIGINT      NOT NULL COMMENT '이미지를 소유한 공지',
    storage_key   VARCHAR(50) NOT NULL COMMENT '비공개 저장 키, 외부 노출 금지',
    format        VARCHAR(10) NOT NULL COMMENT '재인코딩한 이미지 MIME 형식',
    size_bytes    BIGINT      NOT NULL COMMENT '저장 파일의 바이트 수',
    width         INT         NOT NULL COMMENT '저장 이미지 너비',
    height        INT         NOT NULL COMMENT '저장 이미지 높이',
    display_order INT         NOT NULL COMMENT '공지 안의 표시 순서, 0부터 4',

    PRIMARY KEY (image_id),
    CONSTRAINT uk_notice_image_key UNIQUE (storage_key),
    CONSTRAINT uk_notice_image_order UNIQUE (notice_id, display_order),
    CONSTRAINT fk_notice_image_notice FOREIGN KEY (notice_id)
        REFERENCES notice (id) ON DELETE CASCADE,
    CONSTRAINT chk_notice_image_format CHECK (format IN ('image/jpeg', 'image/png')),
    CONSTRAINT chk_notice_image_size CHECK (size_bytes > 0),
    CONSTRAINT chk_notice_image_dimensions CHECK (
        width BETWEEN 1 AND 2048 AND height BETWEEN 1 AND 2048
    ),
    CONSTRAINT chk_notice_image_order CHECK (display_order BETWEEN 0 AND 4)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '공지 상세용 비공개 사진, 원본과 썸네일은 보관하지 않음';

CREATE TABLE notice_image_deletion (
    storage_key VARCHAR(50) NOT NULL COMMENT 'commit 후 삭제할 비공개 파일 키',
    created_at  DATETIME(6) NOT NULL COMMENT '파일 삭제 예약 시각, UTC',
    PRIMARY KEY (storage_key)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '파일 삭제 실패 또는 commit 직후 중단 때 재시도할 삭제 대기 기록';
