CREATE TABLE child (
    id          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '학생 식별자',
    parent_id   BIGINT        NOT NULL COMMENT '대표 학부모 계정 식별자',
    name        VARCHAR(100)  NOT NULL COMMENT '학생 이름',
    birth_date  DATE          NULL COMMENT '생년월일, 미등록 시 NULL',
    gender      VARCHAR(30)   NULL COMMENT '성별, MALE·FEMALE 중 하나이며 미등록 시 NULL',
    swim_level  VARCHAR(30)   NOT NULL DEFAULT 'UNASSESSED' COMMENT '수영 단계, UNASSESSED·WHITE·YELLOW·BLUE·RED·BLACK 중 하나',
    health_note VARCHAR(1000) NULL COMMENT '건강 관련 참고 사항, 미등록 시 NULL',
    status      VARCHAR(30)   NOT NULL DEFAULT 'ACTIVE' COMMENT '학생 상태, ACTIVE·INACTIVE 중 하나',
    created_at  DATETIME(6)   NOT NULL COMMENT '생성 시각, UTC',
    updated_at  DATETIME(6)   NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT fk_child_parent
        FOREIGN KEY (parent_id) REFERENCES app_user (id) ON DELETE RESTRICT,

    INDEX idx_child_parent_status (parent_id, status)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '대표 학부모 계정에 연결된 학생';
