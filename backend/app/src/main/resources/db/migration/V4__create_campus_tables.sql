CREATE TABLE station (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(64) NOT NULL,
    area VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    node_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    capacity INT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_station_code (code),
    UNIQUE KEY uq_station_node_code (node_code),
    KEY ix_station_area_name (area, name),
    CONSTRAINT ck_station_code CHECK (code <> ''),
    CONSTRAINT ck_station_name CHECK (TRIM(name) <> ''),
    CONSTRAINT ck_station_area CHECK (area <> ''),
    CONSTRAINT ck_station_node_code CHECK (node_code <> ''),
    CONSTRAINT ck_station_capacity CHECK (capacity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE station_policy (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    station_id BIGINT UNSIGNED NOT NULL,
    base_target INT UNSIGNED NOT NULL,
    urgent_pct INT UNSIGNED NOT NULL DEFAULT 10,
    trigger_pct INT UNSIGNED NOT NULL DEFAULT 20,
    clear_pct INT UNSIGNED NOT NULL DEFAULT 40,
    cooldown_minutes INT UNSIGNED NOT NULL DEFAULT 10,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_station_policy_station (station_id),
    CONSTRAINT fk_station_policy_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_station_policy_pct CHECK (
        urgent_pct > 0
        AND urgent_pct < trigger_pct
        AND trigger_pct < clear_pct
        AND clear_pct <= 100
    ),
    CONSTRAINT ck_station_policy_cooldown CHECK (cooldown_minutes > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE campus_event (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    name VARCHAR(80) NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    local_time TIME NOT NULL,
    weekdays INT UNSIGNED NOT NULL,
    enabled TINYINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY ix_campus_event_enabled_time (enabled, local_time),
    CONSTRAINT ck_campus_event_name CHECK (TRIM(name) <> ''),
    CONSTRAINT ck_campus_event_kind CHECK (
        kind IN ('CLASS_START', 'CLASS_END', 'MEAL', 'LIBRARY_OPEN', 'LIBRARY_CLOSE')
    ),
    CONSTRAINT ck_campus_event_local_time CHECK (local_time >= '00:00:00' AND local_time <= '23:59:59'),
    CONSTRAINT ck_campus_event_weekdays CHECK (weekdays BETWEEN 1 AND 127),
    CONSTRAINT ck_campus_event_enabled CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE event_target (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id BIGINT UNSIGNED NOT NULL,
    station_id BIGINT UNSIGNED NOT NULL,
    target_mode VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_value INT NOT NULL,
    direction VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rationale VARCHAR(256) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_event_target_event_station (event_id, station_id),
    KEY ix_event_target_station_event (station_id, event_id),
    CONSTRAINT fk_event_target_event FOREIGN KEY (event_id) REFERENCES campus_event (id) ON DELETE RESTRICT,
    CONSTRAINT fk_event_target_station FOREIGN KEY (station_id) REFERENCES station (id) ON DELETE RESTRICT,
    CONSTRAINT ck_event_target_target_mode CHECK (target_mode IN ('ABSOLUTE', 'DELTA')),
    CONSTRAINT ck_event_target_direction CHECK (direction IN ('SUPPLY', 'DEMAND')),
    CONSTRAINT ck_event_target_rationale CHECK (TRIM(rationale) <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
