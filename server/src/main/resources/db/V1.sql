CREATE TABLE IF NOT EXISTS nodes (
    node_id VARCHAR(36) PRIMARY KEY,
    hostname VARCHAR(510) NOT NULL,
    os VARCHAR(16) NOT NULL,
    os_version VARCHAR(510),
    architecture VARCHAR(16) NOT NULL,
    logical_cpu_count INT,
    collector_version VARCHAR(128) NOT NULL,
    registered_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    last_source_address VARCHAR(45)
);

CREATE TABLE IF NOT EXISTS measurements (
    node_id VARCHAR(36) NOT NULL REFERENCES nodes(node_id),
    measurement_id VARCHAR(36) NOT NULL,
    measured_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    received_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    cpu_usage CLOB,
    sample_duration_ms INT NOT NULL,
    ram_total BIGINT,
    ram_available BIGINT,
    ram_free BIGINT,
    filesystems_known BOOLEAN NOT NULL,
    PRIMARY KEY(node_id, measurement_id),
    CHECK(sample_duration_ms BETWEEN 100 AND 600000)
);

CREATE INDEX IF NOT EXISTS measurements_history ON measurements(node_id, received_at, measurement_id);

CREATE TABLE IF NOT EXISTS filesystem_measurements (
    node_id VARCHAR(36) NOT NULL,
    measurement_id VARCHAR(36) NOT NULL,
    mount_point VARCHAR(8192) NOT NULL,
    ordinal INT NOT NULL,
    device VARCHAR(8192),
    fs_type VARCHAR(128),
    total_bytes BIGINT,
    free_bytes BIGINT,
    available_bytes BIGINT,
    PRIMARY KEY(node_id, measurement_id, mount_point),
    UNIQUE(node_id, measurement_id, ordinal),
    FOREIGN KEY(node_id, measurement_id) REFERENCES measurements(node_id, measurement_id) ON DELETE CASCADE
);
