-- 校园共享单车潮汐调度系统 9 张核心表（幂等初始化脚本）

CREATE TABLE IF NOT EXISTS sys_admin (
    id            BIGINT PRIMARY KEY AUTO_INCREMENT,
    username      VARCHAR(64)  NOT NULL UNIQUE,
    password_hash VARCHAR(128) NOT NULL,
    role          VARCHAR(32)  NOT NULL DEFAULT 'ADMIN',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 预置管理员：admin / 123456（SHA-256("campus-bike:123456")）
INSERT IGNORE INTO sys_admin (username, password_hash, role)
VALUES ('admin', '28ea4a7e0ef48d558acaaf073a0d4753470758ed59ebd0ebf0c0a3e95a3d6bc3', 'ADMIN');

CREATE TABLE IF NOT EXISTS simulation_state (
    id               BIGINT PRIMARY KEY,
    scenario_version VARCHAR(64) NOT NULL,
    seed             BIGINT      NOT NULL,
    clock            VARCHAR(16) NOT NULL DEFAULT 'PAUSED',
    mode             VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    sim_at           DATETIME    NOT NULL,
    start_at         DATETIME    NOT NULL,
    speed            INT         NOT NULL DEFAULT 30,
    cursor_no        BIGINT      NOT NULL DEFAULT 0,
    updated_at       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS station (
    id            BIGINT PRIMARY KEY AUTO_INCREMENT,
    code          VARCHAR(16) NOT NULL UNIQUE,
    name          VARCHAR(64) NOT NULL,
    area          VARCHAR(16) NOT NULL,
    node_code     VARCHAR(16) NOT NULL,
    capacity      INT         NOT NULL,
    base_target   INT         NOT NULL,
    urgent_pct    INT         NOT NULL DEFAULT 10,
    trigger_pct   INT         NOT NULL DEFAULT 20,
    clear_pct     INT         NOT NULL DEFAULT 40,
    initial_bikes INT         NOT NULL,
    on_hand       INT         NOT NULL,
    reserved_out  INT         NOT NULL DEFAULT 0,
    reserved_in   INT         NOT NULL DEFAULT 0,
    alert_open    TINYINT(1)  NOT NULL DEFAULT 0,
    updated_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS campus_event (
    id           BIGINT PRIMARY KEY AUTO_INCREMENT,
    code         VARCHAR(32) NOT NULL UNIQUE,
    name         VARCHAR(64) NOT NULL,
    kind         VARCHAR(32) NOT NULL,
    local_time   VARCHAR(16) NOT NULL,
    lead_minutes INT         NOT NULL DEFAULT 30,
    weekdays     VARCHAR(32) NOT NULL,
    enabled      TINYINT(1)  NOT NULL DEFAULT 1,
    targets_json JSON        NOT NULL,
    updated_at   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dispatch_truck (
    id             BIGINT PRIMARY KEY AUTO_INCREMENT,
    code           VARCHAR(16) NOT NULL UNIQUE,
    area           VARCHAR(16) NOT NULL,
    depot_code     VARCHAR(16) NOT NULL,
    capacity       INT         NOT NULL DEFAULT 20,
    enabled        TINYINT(1)  NOT NULL DEFAULT 1,
    state          VARCHAR(16) NOT NULL DEFAULT 'IDLE',
    node_code      VARCHAR(16) NOT NULL,
    cargo          INT         NOT NULL DEFAULT 0,
    available_at   DATETIME    NOT NULL,
    active_trip_id BIGINT      NULL,
    updated_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dispatch_task (
    id         BIGINT PRIMARY KEY AUTO_INCREMENT,
    source     VARCHAR(16)  NOT NULL,
    task_type  VARCHAR(16)  NOT NULL,
    station_id BIGINT       NOT NULL,
    event_id   BIGINT       NULL,
    priority   INT          NOT NULL DEFAULT 3,
    urgency    VARCHAR(16)  NOT NULL DEFAULT 'NORMAL',
    quantity   INT          NOT NULL,
    delivered  INT          NOT NULL DEFAULT 0,
    state      VARCHAR(16)  NOT NULL DEFAULT 'WAITING',
    deadline   DATETIME     NULL,
    note       VARCHAR(255) NULL,
    sim_at     DATETIME     NOT NULL,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dispatch_plan (
    id               BIGINT PRIMARY KEY AUTO_INCREMENT,
    source           VARCHAR(16) NOT NULL,
    state            VARCHAR(16) NOT NULL,
    total_bikes      INT         NOT NULL DEFAULT 0,
    delivered_bikes  INT         NOT NULL DEFAULT 0,
    total_distance_m BIGINT      NOT NULL DEFAULT 0,
    sim_at           DATETIME    NOT NULL,
    finish_at        DATETIME    NULL,
    created_at       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dispatch_trip (
    id                 BIGINT PRIMARY KEY AUTO_INCREMENT,
    plan_id            BIGINT      NOT NULL,
    trip_no            INT         NOT NULL,
    truck_id           BIGINT      NOT NULL,
    pickup_station_id  BIGINT      NOT NULL,
    dropoff_station_id BIGINT      NOT NULL,
    quantity           INT         NOT NULL,
    distance_m         INT         NOT NULL,
    traveled_m         INT         NOT NULL DEFAULT 0,
    state              VARCHAR(16) NOT NULL,
    depart_at          DATETIME    NOT NULL,
    eta                DATETIME    NOT NULL,
    finish_at          DATETIME    NULL,
    route_json         JSON        NOT NULL,
    stops_json         JSON        NOT NULL,
    created_at         DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ride_record (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    from_station_id BIGINT   NOT NULL,
    to_station_id   BIGINT   NOT NULL,
    quantity        INT      NOT NULL,
    sim_at          DATETIME NOT NULL,
    INDEX idx_ride_sim_from (from_station_id, sim_at),
    INDEX idx_ride_sim_to (to_station_id, sim_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
