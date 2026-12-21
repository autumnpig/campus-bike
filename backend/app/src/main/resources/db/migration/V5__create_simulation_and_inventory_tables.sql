CREATE TABLE simulation_run (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    active_slot TINYINT UNSIGNED NULL,
    clock VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STOPPED',
    mode VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'AUTO',
    mode_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    sim_at DATETIME(3) NOT NULL,
    speed DECIMAL(8, 2) NOT NULL DEFAULT 1.00,
    tick_seconds INT UNSIGNED NOT NULL DEFAULT 60,
    seed BIGINT NOT NULL,
    scene_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    start_at DATETIME(3) NOT NULL,
    scene_snapshot JSON NOT NULL,
    cursor_no BIGINT UNSIGNED NOT NULL DEFAULT 0,
    phase VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'READY',
    config_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    step_target_sim_at DATETIME(3) NULL,
    step_request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    last_code INT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_simulation_run_active_slot (active_slot),
    KEY ix_simulation_run_created (created_at),
    CONSTRAINT ck_simulation_run_active_slot CHECK (active_slot IS NULL OR active_slot = 1),
    CONSTRAINT ck_simulation_run_clock CHECK (clock IN ('STOPPED', 'RUNNING', 'PAUSED', 'FAULTED')),
    CONSTRAINT ck_simulation_run_mode CHECK (mode IN ('AUTO', 'MANUAL')),
    CONSTRAINT ck_simulation_run_speed CHECK (speed > 0),
    CONSTRAINT ck_simulation_run_tick_seconds CHECK (tick_seconds = 60),
    CONSTRAINT ck_simulation_run_scene_version CHECK (scene_version <> ''),
    CONSTRAINT ck_simulation_run_phase CHECK (
        phase IN ('READY', 'CLOCK', 'TRANSPORT', 'RETRY', 'RIDE', 'EVENT', 'DISPATCH', 'AUDIT')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE station_inventory (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    station_id BIGINT UNSIGNED NOT NULL,
    on_hand INT UNSIGNED NOT NULL,
    reserved_out INT UNSIGNED NOT NULL DEFAULT 0,
    reserved_in INT UNSIGNED NOT NULL DEFAULT 0,
    alert_open TINYINT UNSIGNED NOT NULL DEFAULT 0,
    alert_cycle BIGINT UNSIGNED NOT NULL DEFAULT 0,
    cooldown_until DATETIME(3) NULL,
    sim_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_station_inventory_run_station (run_id, station_id),
    KEY ix_station_inventory_station (station_id),
    CONSTRAINT fk_station_inventory_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_station_inventory_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_station_inventory_reserved_out CHECK (reserved_out <= on_hand),
    CONSTRAINT ck_station_inventory_alert_open CHECK (alert_open IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dispatch_truck (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    area VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    capacity INT UNSIGNED NOT NULL DEFAULT 20,
    enabled TINYINT UNSIGNED NOT NULL DEFAULT 1,
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'IDLE',
    node_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cargo INT UNSIGNED NOT NULL DEFAULT 0,
    available_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_dispatch_truck_run_code (run_id, code),
    KEY ix_dispatch_truck_pool (run_id, enabled, state, available_at),
    CONSTRAINT fk_dispatch_truck_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT ck_dispatch_truck_code CHECK (code <> ''),
    CONSTRAINT ck_dispatch_truck_area CHECK (area IS NULL OR area <> ''),
    CONSTRAINT ck_dispatch_truck_capacity CHECK (capacity BETWEEN 1 AND 30),
    CONSTRAINT ck_dispatch_truck_enabled CHECK (enabled IN (0, 1)),
    CONSTRAINT ck_dispatch_truck_state CHECK (
        state IN ('IDLE', 'TO_PICKUP', 'LOADING', 'IN_TRANSIT', 'UNLOADING', 'BLOCKED')
    ),
    CONSTRAINT ck_dispatch_truck_node_code CHECK (node_code <> ''),
    CONSTRAINT ck_dispatch_truck_cargo CHECK (cargo <= capacity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- batch_id 指向 execution_batch(id)，该表在后续迁移创建后补充外键。
CREATE TABLE inventory_movement (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id BIGINT UNSIGNED NOT NULL,
    movement_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cursor_no BIGINT UNSIGNED NULL,
    batch_id BIGINT UNSIGNED NULL,
    from_station_id BIGINT UNSIGNED NULL,
    to_station_id BIGINT UNSIGNED NULL,
    truck_id BIGINT UNSIGNED NULL,
    quantity INT UNSIGNED NOT NULL,
    sim_at DATETIME(3) NOT NULL,
    balances JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_inventory_movement_run_key (run_id, movement_key),
    UNIQUE KEY uq_inventory_movement_batch (batch_id),
    KEY ix_inventory_movement_run_from (run_id, from_station_id, sim_at),
    KEY ix_inventory_movement_run_to (run_id, to_station_id, sim_at),
    KEY ix_inventory_movement_run_cursor (run_id, cursor_no),
    KEY ix_inventory_movement_from_station (from_station_id),
    KEY ix_inventory_movement_to_station (to_station_id),
    KEY ix_inventory_movement_truck (truck_id),
    CONSTRAINT fk_inventory_movement_run FOREIGN KEY (run_id) REFERENCES simulation_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_inventory_movement_from_station FOREIGN KEY (from_station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT fk_inventory_movement_to_station FOREIGN KEY (to_station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT fk_inventory_movement_truck FOREIGN KEY (truck_id) REFERENCES dispatch_truck (id) ON DELETE RESTRICT,
    CONSTRAINT ck_inventory_movement_movement_key CHECK (movement_key <> ''),
    CONSTRAINT ck_inventory_movement_kind CHECK (kind IN ('INIT', 'RIDE', 'LOAD', 'UNLOAD')),
    CONSTRAINT ck_inventory_movement_quantity CHECK (quantity > 0),
    CONSTRAINT ck_inventory_movement_participants CHECK (
        (kind = 'INIT' AND from_station_id IS NULL AND to_station_id IS NOT NULL AND truck_id IS NULL)
        OR (
            kind = 'RIDE'
            AND from_station_id IS NOT NULL
            AND to_station_id IS NOT NULL
            AND from_station_id <> to_station_id
            AND truck_id IS NULL
        )
        OR (
            kind = 'LOAD'
            AND from_station_id IS NOT NULL
            AND to_station_id IS NULL
            AND truck_id IS NOT NULL
        )
        OR (
            kind = 'UNLOAD'
            AND from_station_id IS NULL
            AND to_station_id IS NOT NULL
            AND truck_id IS NOT NULL
        )
    ),
    CONSTRAINT ck_inventory_movement_batch CHECK (
        (kind IN ('LOAD', 'UNLOAD') AND batch_id IS NOT NULL)
        OR (kind IN ('INIT', 'RIDE') AND batch_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
