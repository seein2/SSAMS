CREATE TABLE page_view (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '화면 조회 기록 식별자',
    user_id     BIGINT      NOT NULL COMMENT '화면 조회 계정 식별자',
    visit_no    BIGINT      NOT NULL COMMENT '계정별 방문 번호, 1부터 시작',
    screen_code VARCHAR(50) NOT NULL COMMENT '화면 코드',
    viewed_at   DATETIME(6) NOT NULL COMMENT '화면 조회 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT fk_page_view_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT chk_page_view_visit_no CHECK (visit_no > 0),
    INDEX idx_page_view_user_visit (user_id, visit_no, viewed_at),
    INDEX idx_page_view_viewed_at (viewed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '로그인 계정의 화면 조회 기록';
