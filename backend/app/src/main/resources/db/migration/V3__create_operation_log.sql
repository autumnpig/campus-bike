CREATE TABLE operation_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    admin_id BIGINT UNSIGNED NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result_code INT UNSIGNED NOT NULL DEFAULT 0,
    sim_at DATETIME(3) NULL,
    detail JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY ix_operation_log_request (request_id, id),
    KEY ix_operation_log_admin (admin_id, created_at),
    KEY ix_operation_log_created (created_at, id),
    CONSTRAINT fk_operation_log_admin FOREIGN KEY (admin_id) REFERENCES admin_account (id),
    CONSTRAINT ck_operation_log_state CHECK (state IN ('ACCEPTED', 'SUCCEEDED', 'REJECTED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
