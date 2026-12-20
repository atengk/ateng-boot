CREATE TABLE IF NOT EXISTS plugin_workflow_definition (
    id BIGINT PRIMARY KEY,
    process_code VARCHAR(64) NOT NULL,
    process_name VARCHAR(128) NOT NULL,
    host_ds_key VARCHAR(64) NOT NULL,
    module_name VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL
);

INSERT INTO plugin_workflow_definition (id, process_code, process_name, host_ds_key, module_name, status)
VALUES
    (101, 'LEAVE_APPROVAL', '请假审批流', '${ateng_ds_key}', '${ateng_module_name}', 'ACTIVE'),
    (102, 'EXPENSE_CLAIM', '费用报销流', '${ateng_ds_key}', '${ateng_module_name}', 'ACTIVE');
