ALTER TABLE app_user
    MODIFY COLUMN login_id VARCHAR(100) NULL,
    MODIFY COLUMN password_hash VARCHAR(255) NULL;

UPDATE app_user
SET login_id = NULL,
    password_hash = NULL,
    updated_at = UTC_TIMESTAMP(6)
WHERE role = 'PARENT'
  AND status = 'INVITED';

ALTER TABLE app_user
    ADD CONSTRAINT chk_app_user_invited_credentials CHECK (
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
    );

CREATE TABLE account_invitation (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    user_id      BIGINT      NOT NULL,
    token_hash   CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at   DATETIME(6) NOT NULL,
    accepted_at  DATETIME(6) NULL,
    revoked_at   DATETIME(6) NULL,
    created_at   DATETIME(6) NOT NULL,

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
    COLLATE = utf8mb4_0900_ai_ci;
