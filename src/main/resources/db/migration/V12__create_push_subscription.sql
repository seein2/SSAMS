CREATE TABLE push_subscription (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '기기별 알림 구독 식별자',
    user_id       BIGINT        NOT NULL COMMENT '알림을 허용한 학부모 계정',
    device_token  VARCHAR(43)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '현재 브라우저 연결 확인용 비밀 쿠키',
    endpoint_hash VARCHAR(64)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '기기 수신 주소의 SHA-256 중복 방지 값',
    endpoint      VARCHAR(2048) NOT NULL COMMENT '브라우저 푸시 서비스 수신 주소',
    p256dh        VARCHAR(87)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '브라우저가 발급한 암호화 공개키',
    auth          VARCHAR(22)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '브라우저가 발급한 메시지 암호화 비밀값',
    created_at    DATETIME(6)   NOT NULL COMMENT '알림 연결 시각, UTC',
    updated_at    DATETIME(6)   NOT NULL COMMENT '마지막 변경 시각, UTC',
    PRIMARY KEY (id),
    CONSTRAINT uk_push_device_token UNIQUE (device_token),
    CONSTRAINT uk_push_endpoint_hash UNIQUE (endpoint_hash),
    CONSTRAINT fk_push_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    INDEX idx_push_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '알림을 켠 기기만 저장하며 OFF·로그아웃 때 삭제';
