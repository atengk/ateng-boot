CREATE TABLE IF NOT EXISTS plugin_billing_plan (
    id BIGINT PRIMARY KEY,
    plan_code VARCHAR(64) NOT NULL,
    plan_name VARCHAR(128) NOT NULL,
    currency VARCHAR(16) NOT NULL,
    monthly_price INT NOT NULL,
    module_name VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL
);

INSERT INTO plugin_billing_plan (id, plan_code, plan_name, currency, monthly_price, module_name, status)
VALUES
    (201, 'PRO_MONTHLY', '专业版月付套餐', '${currency}', 199, '${ateng_module_name}', 'ACTIVE'),
    (202, 'ENT_ANNUAL', '企业版年付套餐', '${currency}', 1999, '${ateng_module_name}', 'ACTIVE');
