CREATE TABLE vendor_pg_audit (
    id BIGINT PRIMARY KEY,
    role_name VARCHAR(64) NOT NULL
);

INSERT INTO vendor_pg_audit (id, role_name) VALUES (1, 'pg_vendor_ready');
