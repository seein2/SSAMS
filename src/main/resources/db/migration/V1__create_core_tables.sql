CREATE TABLE app_user (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    role             VARCHAR(30)  NOT NULL,
    login_id         VARCHAR(100) NOT NULL,
    password_hash    VARCHAR(255) NOT NULL,
    name             VARCHAR(100) NOT NULL,
    phone            VARCHAR(30)  NULL,
    email            VARCHAR(254) NULL,
    preferred_lang   VARCHAR(10)  NOT NULL DEFAULT 'ko',
    status           VARCHAR(30)  NOT NULL DEFAULT 'INVITED',
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT uk_app_user_login_id UNIQUE (login_id)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE child (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    parent_id    BIGINT        NOT NULL,
    name         VARCHAR(100)  NOT NULL,
    birth_date   DATE          NULL,
    gender       VARCHAR(30)   NULL,
    swim_level   VARCHAR(30)   NOT NULL DEFAULT 'UNASSESSED',
    health_note  VARCHAR(1000) NULL,
    status       VARCHAR(30)   NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT fk_child_parent FOREIGN KEY (parent_id) REFERENCES app_user (id) ON DELETE RESTRICT,

    INDEX idx_child_parent_status (parent_id, status)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci;