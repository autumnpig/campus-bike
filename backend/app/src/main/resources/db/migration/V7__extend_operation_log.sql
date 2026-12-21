ALTER TABLE operation_log
    ADD COLUMN run_id BIGINT UNSIGNED NULL,
    ADD COLUMN dedup_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN source VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN station_id BIGINT UNSIGNED NULL,
    ADD COLUMN task_id BIGINT UNSIGNED NULL,
    ADD COLUMN plan_id BIGINT UNSIGNED NULL,
    ADD COLUMN batch_id BIGINT UNSIGNED NULL;

ALTER TABLE operation_log
    ADD UNIQUE KEY uq_operation_log_dedup_key (dedup_key),
    ADD KEY ix_operation_log_plan_created (plan_id, created_at),
    ADD KEY ix_operation_log_run_station_reason (run_id, station_id, reason, sim_at),
    ADD KEY ix_operation_log_station (station_id),
    ADD KEY ix_operation_log_task (task_id),
    ADD KEY ix_operation_log_batch (batch_id),
    ADD CONSTRAINT fk_operation_log_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_operation_log_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_operation_log_task FOREIGN KEY (task_id) REFERENCES dispatch_task (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_operation_log_plan FOREIGN KEY (plan_id) REFERENCES dispatch_plan (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_operation_log_batch FOREIGN KEY (batch_id) REFERENCES execution_batch (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_operation_log_dedup_key CHECK (dedup_key IS NULL OR dedup_key <> ''),
    ADD CONSTRAINT ck_operation_log_payload_hash CHECK (
        payload_hash IS NULL OR CHAR_LENGTH(payload_hash) = 64
    ),
    ADD CONSTRAINT ck_operation_log_source CHECK (
        source IS NULL OR source IN ('EVENT', 'PATROL', 'REPORT', 'MANUAL', 'COMPENSATION')
    ),
    ADD CONSTRAINT ck_operation_log_reason CHECK (
        reason IS NULL OR reason IN (
            'EVENT_WINDOW', 'THRESHOLD', 'SHORTAGE_REPORT', 'SURPLUS_REPORT',
            'MANUAL_TASK', 'MANUAL_INSPECTION', 'EVENT_RERUN', 'REVERSAL'
        )
    );