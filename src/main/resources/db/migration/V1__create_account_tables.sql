CREATE TABLE app_user (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '계정 식별자',
    role           VARCHAR(30)  NOT NULL COMMENT '계정 역할, ADMIN·COACH·PARENT 중 하나',
    login_id       VARCHAR(100) NULL COMMENT '로그인 아이디, 초대 대기 학부모는 NULL',
    password_hash  VARCHAR(255) NULL COMMENT '암호화된 비밀번호 해시, 초대 대기 학부모는 NULL',
    name           VARCHAR(100) NOT NULL COMMENT '사용자 이름',
    phone          VARCHAR(30)  NULL COMMENT '연락처 전화번호, 미등록 시 NULL',
    email          VARCHAR(254) NULL COMMENT '연락처 이메일 주소, 미등록 시 NULL',
    preferred_lang VARCHAR(10)  NOT NULL DEFAULT 'ko' COMMENT '선호 언어 코드, ko 또는 en',
    status         VARCHAR(30)  NOT NULL DEFAULT 'INVITED' COMMENT '계정 상태, INVITED·ACTIVE·SUSPENDED·WITHDRAWN 중 하나',
    created_at     DATETIME(6)  NOT NULL COMMENT '생성 시각, UTC',
    updated_at     DATETIME(6)  NOT NULL COMMENT '마지막 수정 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT uk_app_user_login_id UNIQUE (login_id),
    CONSTRAINT chk_app_user_invited_credentials CHECK (
        (
            role = 'PARENT'
            AND status = 'INVITED'
            AND login_id IS NULL
            AND password_hash IS NULL
        )
        OR
        (
            (role <> 'PARENT' OR status <> 'INVITED')
            AND login_id IS NOT NULL
            AND password_hash IS NOT NULL
        )
    )
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '관리자, 코치, 학부모 계정';

CREATE TABLE account_invitation (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '계정 활성화 초대 식별자',
    user_id     BIGINT      NOT NULL COMMENT '초대 대상 학부모 계정 식별자',
    token_hash  CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '초대 코드의 SHA-256 해시',
    expires_at  DATETIME(6) NOT NULL COMMENT '초대 만료 시각, UTC',
    accepted_at DATETIME(6) NULL COMMENT '초대 수락 시각, 미수락 시 NULL, UTC',
    revoked_at  DATETIME(6) NULL COMMENT '초대 취소 시각, 미취소 시 NULL, UTC',
    created_at  DATETIME(6) NOT NULL COMMENT '초대 발급 시각, UTC',

    PRIMARY KEY (id),
    CONSTRAINT uk_account_invitation_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_account_invitation_user
        FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_account_invitation_terminal_state CHECK (
        accepted_at IS NULL OR revoked_at IS NULL
    ),
    CONSTRAINT chk_account_invitation_expiration CHECK (
        expires_at > created_at
    ),

    INDEX idx_account_invitation_user_open (user_id, accepted_at, revoked_at, id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '초대 대기 학부모의 계정 활성화 초대';
