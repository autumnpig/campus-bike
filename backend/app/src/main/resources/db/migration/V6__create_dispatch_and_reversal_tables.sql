CREATE TABLE dispatch_task (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    demand_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_instance_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    demand_round INT UNSIGNED NOT NULL DEFAULT 1,
    source VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    station_id BIGINT UNSIGNED NOT NULL,
    pickup_id BIGINT UNSIGNED NULL,
    event_id BIGINT UNSIGNED NULL,
    priority TINYINT UNSIGNED NOT NULL,
    deadline DATETIME(3) NULL,
    urgency VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'WAITING',
    quantity INT UNSIGNED NOT NULL,
    delivered INT UNSIGNED NOT NULL DEFAULT 0,
    claimed_pending INT UNSIGNED NOT NULL DEFAULT 0,
    truck_id BIGINT UNSIGNED NULL,
    cancel_requested TINYINT UNSIGNED NOT NULL DEFAULT 0,
    sim_at DATETIME(3) NOT NULL,
    result_code INT UNSIGNED NOT NULL DEFAULT 0,
    snapshot JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_dispatch_task_run_demand (run_id, demand_key),
    UNIQUE KEY uq_dispatch_task_run_station_event_round (
        run_id, station_id, event_instance_id, demand_round
    ),
    KEY ix_dispatch_task_pool (run_id, state, priority, deadline),
    KEY ix_dispatch_task_station_state (run_id, station_id, state),
    KEY ix_dispatch_task_truck_state (truck_id, state),
    KEY ix_dispatch_task_station (station_id),
    KEY ix_dispatch_task_pickup (pickup_id),
    KEY ix_dispatch_task_event (event_id),
    CONSTRAINT fk_dispatch_task_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_task_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_task_pickup FOREIGN KEY (pickup_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_task_event FOREIGN KEY (event_id) REFERENCES campus_event (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_task_truck FOREIGN KEY (truck_id) REFERENCES dispatch_truck (id) ON DELETE RESTRICT,
    CONSTRAINT ck_dispatch_task_demand_key CHECK (demand_key <> ''),
    CONSTRAINT ck_dispatch_task_event_instance CHECK (
        event_instance_id IS NULL OR event_instance_id <> ''
    ),
    CONSTRAINT ck_dispatch_task_demand_round CHECK (demand_round >= 1),
    CONSTRAINT ck_dispatch_task_source CHECK (
        source IN ('EVENT', 'PATROL', 'REPORT', 'MANUAL', 'COMPENSATION')
    ),
    CONSTRAINT ck_dispatch_task_type CHECK (
        task_type IN ('PRE_DISPATCH', 'REPLENISH', 'COMPENSATE')
    ),
    CONSTRAINT ck_dispatch_task_reason CHECK (
        reason IN (
            'EVENT_WINDOW', 'THRESHOLD', 'SHORTAGE_REPORT', 'SURPLUS_REPORT',
            'MANUAL_TASK', 'MANUAL_INSPECTION', 'EVENT_RERUN', 'REVERSAL'
        )
    ),
    CONSTRAINT ck_dispatch_task_priority CHECK (priority BETWEEN 1 AND 4),
    CONSTRAINT ck_dispatch_task_urgency CHECK (urgency IN ('HIGH', 'LOW', 'NORMAL')),
    CONSTRAINT ck_dispatch_task_state CHECK (
        state IN ('WAITING', 'CLAIMED', 'EXECUTING', 'COMPLETED', 'CANCELLED', 'EXPIRED', 'FAILED')
    ),
    CONSTRAINT ck_dispatch_task_quantity CHECK (quantity > 0),
    CONSTRAINT ck_dispatch_task_delivered CHECK (delivered <= quantity),
    CONSTRAINT ck_dispatch_task_claimed CHECK (delivered + claimed_pending <= quantity),
    CONSTRAINT ck_dispatch_task_cancel_requested CHECK (cancel_requested IN (0, 1)),
    CONSTRAINT ck_dispatch_task_event_required CHECK (
        task_type <> 'PRE_DISPATCH' OR event_instance_id IS NOT NULL
    ),
    CONSTRAINT ck_dispatch_task_pickup_required CHECK (
        task_type <> 'COMPENSATE' OR pickup_id IS NOT NULL
    ),
    CONSTRAINT ck_dispatch_task_deadline_required CHECK (
        task_type <> 'PRE_DISPATCH' OR deadline IS NOT NULL
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dispatch_plan (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    execution_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cycle_no BIGINT UNSIGNED NOT NULL,
    mode_epoch BIGINT UNSIGNED NOT NULL,
    source VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    claimed INT UNSIGNED NOT NULL,
    delivered INT UNSIGNED NOT NULL DEFAULT 0,
    sim_at DATETIME(3) NOT NULL,
    finish_at DATETIME(3) NULL,
    cancel_requested TINYINT UNSIGNED NOT NULL DEFAULT 0,
    result_code INT UNSIGNED NOT NULL DEFAULT 0,
    snapshot JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_dispatch_plan_run_execution (run_id, execution_key),
    UNIQUE KEY uq_dispatch_plan_run_cycle (run_id, cycle_no),
    KEY ix_dispatch_plan_state_created (run_id, state, created_at),
    CONSTRAINT fk_dispatch_plan_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT ck_dispatch_plan_execution_key CHECK (execution_key <> ''),
    CONSTRAINT ck_dispatch_plan_source CHECK (
        source IN ('EVENT', 'PATROL', 'REPORT', 'MANUAL', 'COMPENSATION')
    ),
    CONSTRAINT ck_dispatch_plan_state CHECK (
        state IN ('PENDING', 'EXECUTING', 'SUCCESS', 'PARTIAL_SUCCESS', 'FAILED')
    ),
    CONSTRAINT ck_dispatch_plan_claimed CHECK (claimed BETWEEN 1 AND 120),
    CONSTRAINT ck_dispatch_plan_delivered CHECK (delivered <= claimed),
    CONSTRAINT ck_dispatch_plan_cancel_requested CHECK (cancel_requested IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dispatch_trip (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    plan_id BIGINT UNSIGNED NOT NULL,
    trip_no INT UNSIGNED NOT NULL,
    truck_id BIGINT UNSIGNED NOT NULL,
    active_truck_id BIGINT UNSIGNED NULL,
    pickup_id BIGINT UNSIGNED NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RESERVED',
    quantity INT UNSIGNED NOT NULL,
    depart_at DATETIME(3) NULL,
    eta DATETIME(3) NOT NULL,
    finish_at DATETIME(3) NULL,
    distance_m INT UNSIGNED NOT NULL,
    traveled_m INT UNSIGNED NOT NULL DEFAULT 0,
    route JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_dispatch_trip_plan_trip_no (plan_id, trip_no),
    UNIQUE KEY uq_dispatch_trip_active_truck (active_truck_id),
    KEY ix_dispatch_trip_truck_depart (truck_id, depart_at),
    KEY ix_dispatch_trip_pickup (pickup_id),
    CONSTRAINT fk_dispatch_trip_plan FOREIGN KEY (plan_id) REFERENCES dispatch_plan (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_trip_truck FOREIGN KEY (truck_id) REFERENCES dispatch_truck (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_trip_active_truck FOREIGN KEY (active_truck_id) REFERENCES dispatch_truck (id) ON DELETE RESTRICT,
    CONSTRAINT fk_dispatch_trip_pickup FOREIGN KEY (pickup_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_dispatch_trip_trip_no CHECK (trip_no > 0),
    CONSTRAINT ck_dispatch_trip_state CHECK (
        state IN ('RESERVED', 'DEPARTED', 'COMPLETED', 'CANCELLED', 'BLOCKED')
    ),
    CONSTRAINT ck_dispatch_trip_quantity CHECK (quantity BETWEEN 1 AND 30),
    CONSTRAINT ck_dispatch_trip_traveled CHECK (traveled_m <= distance_m),
    CONSTRAINT ck_dispatch_trip_active_truck CHECK (
        (
            state IN ('RESERVED', 'DEPARTED', 'BLOCKED')
            AND active_truck_id IS NOT NULL
            AND active_truck_id = truck_id
        )
        OR (state IN ('COMPLETED', 'CANCELLED') AND active_truck_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE trip_allocation (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    trip_id BIGINT UNSIGNED NOT NULL,
    task_id BIGINT UNSIGNED NOT NULL,
    active_task_id BIGINT UNSIGNED NULL,
    station_id BIGINT UNSIGNED NOT NULL,
    stop_no INT UNSIGNED NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    delivered INT UNSIGNED NOT NULL DEFAULT 0,
    eta DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_trip_allocation_trip_task (trip_id, task_id),
    UNIQUE KEY uq_trip_allocation_active_task (active_task_id),
    KEY ix_trip_allocation_task_trip (task_id, trip_id),
    KEY ix_trip_allocation_trip_stop (trip_id, stop_no),
    KEY ix_trip_allocation_station (station_id),
    CONSTRAINT fk_trip_allocation_trip FOREIGN KEY (trip_id) REFERENCES dispatch_trip (id) ON DELETE RESTRICT,
    CONSTRAINT fk_trip_allocation_task FOREIGN KEY (task_id) REFERENCES dispatch_task (id) ON DELETE RESTRICT,
    CONSTRAINT fk_trip_allocation_active_task FOREIGN KEY (active_task_id) REFERENCES dispatch_task (id) ON DELETE RESTRICT,
    CONSTRAINT fk_trip_allocation_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_trip_allocation_stop_no CHECK (stop_no >= 1),
    CONSTRAINT ck_trip_allocation_quantity CHECK (quantity > 0),
    CONSTRAINT ck_trip_allocation_delivered CHECK (delivered <= quantity),
    CONSTRAINT ck_trip_allocation_active_task CHECK (
        active_task_id IS NULL OR active_task_id = task_id
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE execution_batch (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    trip_id BIGINT UNSIGNED NOT NULL,
    stage VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    stop_no INT UNSIGNED NOT NULL,
    station_id BIGINT UNSIGNED NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    due_at DATETIME(3) NOT NULL,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    retry_count INT UNSIGNED NOT NULL DEFAULT 0,
    retry_at DATETIME(3) NULL,
    result_code INT UNSIGNED NOT NULL DEFAULT 0,
    finish_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_execution_batch_trip_stage_stop (trip_id, stage, stop_no),
    KEY ix_execution_batch_state_due (state, due_at),
    KEY ix_execution_batch_state_retry (state, retry_at),
    KEY ix_execution_batch_station (station_id),
    CONSTRAINT fk_execution_batch_trip FOREIGN KEY (trip_id) REFERENCES dispatch_trip (id) ON DELETE RESTRICT,
    CONSTRAINT fk_execution_batch_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_execution_batch_stage CHECK (stage IN ('LOAD', 'UNLOAD')),
    CONSTRAINT ck_execution_batch_stop_no CHECK (
        (stage = 'LOAD' AND stop_no = 0) OR (stage = 'UNLOAD' AND stop_no >= 1)
    ),
    CONSTRAINT ck_execution_batch_quantity CHECK (quantity > 0),
    CONSTRAINT ck_execution_batch_state CHECK (
        state IN ('PENDING', 'PROCESSING', 'RETRY_WAIT', 'SUCCESS', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT ck_execution_batch_retry_count CHECK (retry_count BETWEEN 0 AND 3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE batch_failure (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    batch_id BIGINT UNSIGNED NOT NULL,
    attempt_no INT UNSIGNED NOT NULL,
    error_code INT UNSIGNED NOT NULL,
    retryable TINYINT UNSIGNED NOT NULL,
    detail VARCHAR(512) NOT NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_batch_failure_batch_attempt (batch_id, attempt_no),
    KEY ix_batch_failure_created (created_at),
    CONSTRAINT fk_batch_failure_batch FOREIGN KEY (batch_id) REFERENCES execution_batch (id) ON DELETE RESTRICT,
    CONSTRAINT ck_batch_failure_attempt_no CHECK (attempt_no BETWEEN 0 AND 3),
    CONSTRAINT ck_batch_failure_error_code CHECK (error_code <> 0),
    CONSTRAINT ck_batch_failure_retryable CHECK (retryable IN (0, 1)),
    CONSTRAINT ck_batch_failure_detail CHECK (TRIM(detail) <> ''),
    CONSTRAINT ck_batch_failure_request_id CHECK (request_id <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE reversal (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    line_no INT UNSIGNED NOT NULL,
    admin_id BIGINT UNSIGNED NOT NULL,
    plan_id BIGINT UNSIGNED NULL,
    task_id BIGINT UNSIGNED NULL,
    allocation_id BIGINT UNSIGNED NULL,
    compensation_task_id BIGINT UNSIGNED NULL,
    quantity INT UNSIGNED NOT NULL DEFAULT 0,
    compensated INT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'REQUESTED',
    reason_text VARCHAR(256) NOT NULL,
    result_code INT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_reversal_run_request_line (run_id, request_key, line_no),
    UNIQUE KEY uq_reversal_compensation_task (compensation_task_id),
    KEY ix_reversal_allocation_state (allocation_id, state),
    KEY ix_reversal_plan_created (plan_id, created_at),
    KEY ix_reversal_task_created (task_id, created_at),
    KEY ix_reversal_admin (admin_id),
    CONSTRAINT fk_reversal_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reversal_admin FOREIGN KEY (admin_id) REFERENCES admin_account (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reversal_plan FOREIGN KEY (plan_id) REFERENCES dispatch_plan (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reversal_task FOREIGN KEY (task_id) REFERENCES dispatch_task (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reversal_allocation FOREIGN KEY (allocation_id) REFERENCES trip_allocation (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reversal_compensation_task FOREIGN KEY (compensation_task_id) REFERENCES dispatch_task (id) ON DELETE RESTRICT,
    CONSTRAINT ck_reversal_request_key CHECK (request_key <> ''),
    CONSTRAINT ck_reversal_line_no CHECK (line_no > 0),
    CONSTRAINT ck_reversal_subject CHECK (
        (plan_id IS NOT NULL AND task_id IS NULL)
        OR (plan_id IS NULL AND task_id IS NOT NULL)
    ),
    CONSTRAINT ck_reversal_compensated CHECK (compensated <= quantity),
    CONSTRAINT ck_reversal_state CHECK (
        state IN ('REQUESTED', 'CANCELLED', 'COMPENSATING', 'COMPENSATED', 'PARTIAL', 'FAILED')
    ),
    CONSTRAINT ck_reversal_reason_text CHECK (TRIM(reason_text) <> ''),
    CONSTRAINT ck_reversal_compensation CHECK (
        state NOT IN ('COMPENSATING', 'COMPENSATED', 'PARTIAL')
        OR (allocation_id IS NOT NULL AND compensation_task_id IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- execution_batch 在本次迁移创建后补充 inventory_movement.batch_id 外键。
ALTER TABLE inventory_movement
    ADD CONSTRAINT fk_inventory_movement_batch
    FOREIGN KEY (batch_id) REFERENCES execution_batch (id) ON DELETE RESTRICT;