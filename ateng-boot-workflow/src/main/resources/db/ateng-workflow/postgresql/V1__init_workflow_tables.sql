-- ateng-boot-workflow PostgreSQL 持久化建表脚本（支持动态表前缀占位符 ${wf_table_prefix}）

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}process_def (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    process_key VARCHAR(128) NOT NULL,
    name VARCHAR(255) NOT NULL,
    category VARCHAR(128),
    status VARCHAR(32) NOT NULL,
    latest_version INTEGER NOT NULL DEFAULT 0,
    published_version INTEGER,
    draft_graph_json TEXT,
    draft_form_schema_json TEXT,
    draft_field_permissions_json TEXT,
    draft_policy_json TEXT,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP,
    deleted BIGINT NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_${wf_table_prefix}def_key ON ${wf_table_prefix}process_def (tenant_id, process_key, deleted);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}def_status ON ${wf_table_prefix}process_def (tenant_id, status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}def_cat ON ${wf_table_prefix}process_def (tenant_id, category);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}process_def_version (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    process_def_id BIGINT NOT NULL,
    process_key VARCHAR(128) NOT NULL,
    version_no INTEGER NOT NULL,
    name VARCHAR(255) NOT NULL,
    category VARCHAR(128),
    graph_json TEXT,
    form_schema_json TEXT,
    field_permissions_json TEXT,
    policy_json TEXT,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_${wf_table_prefix}ver_key ON ${wf_table_prefix}process_def_version (tenant_id, process_key, version_no);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}ver_def ON ${wf_table_prefix}process_def_version (tenant_id, process_def_id);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}instance (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    process_def_id BIGINT NOT NULL,
    process_key VARCHAR(128) NOT NULL,
    version_no INTEGER NOT NULL,
    business_key VARCHAR(128),
    title VARCHAR(255),
    starter_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    form_data_json TEXT,
    variables_json TEXT,
    starter_selected_assignees_json TEXT,
    start_time TIMESTAMP,
    end_time TIMESTAMP,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP,
    deleted BIGINT NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}inst_status ON ${wf_table_prefix}instance (tenant_id, status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}inst_biz ON ${wf_table_prefix}instance (tenant_id, process_key, business_key);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}inst_starter ON ${wf_table_prefix}instance (tenant_id, starter_id);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}inst_def ON ${wf_table_prefix}instance (tenant_id, process_def_id);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}execution_token (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    instance_id BIGINT NOT NULL,
    parent_token_id BIGINT,
    fork_node_id VARCHAR(128),
    join_node_id VARCHAR(128),
    current_node_id VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP,
    deleted BIGINT NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}tok_inst ON ${wf_table_prefix}execution_token (tenant_id, instance_id, status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}tok_parent ON ${wf_table_prefix}execution_token (tenant_id, instance_id, parent_token_id);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}task (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    instance_id BIGINT NOT NULL,
    token_id BIGINT,
    node_id VARCHAR(128) NOT NULL,
    node_name VARCHAR(255),
    assignee_id VARCHAR(64) NOT NULL,
    sign_type VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL,
    comment VARCHAR(1000),
    due_time TIMESTAMP,
    finish_time TIMESTAMP,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP,
    deleted BIGINT NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}task_assignee ON ${wf_table_prefix}task (tenant_id, assignee_id, status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}task_inst ON ${wf_table_prefix}task (tenant_id, instance_id, status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}task_tok ON ${wf_table_prefix}task (tenant_id, instance_id, token_id);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}task_history (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    instance_id BIGINT NOT NULL,
    task_id BIGINT,
    node_id VARCHAR(128),
    node_name VARCHAR(255),
    action_type VARCHAR(32) NOT NULL,
    operator_id VARCHAR(64) NOT NULL,
    target_user_id VARCHAR(64),
    target_node_id VARCHAR(128),
    comment VARCHAR(1000),
    operate_time TIMESTAMP NOT NULL,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}hist_inst ON ${wf_table_prefix}task_history (tenant_id, instance_id);

CREATE TABLE IF NOT EXISTS ${wf_table_prefix}cc_record (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    instance_id BIGINT NOT NULL,
    task_id BIGINT,
    node_id VARCHAR(128),
    node_name VARCHAR(255),
    receiver_id VARCHAR(64) NOT NULL,
    sender_id VARCHAR(64) NOT NULL,
    comment VARCHAR(1000),
    read_status VARCHAR(32) NOT NULL,
    read_time TIMESTAMP,
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    create_time TIMESTAMP,
    update_time TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}cc_recv ON ${wf_table_prefix}cc_record (tenant_id, receiver_id, read_status);
CREATE INDEX IF NOT EXISTS idx_${wf_table_prefix}cc_inst ON ${wf_table_prefix}cc_record (tenant_id, instance_id);
