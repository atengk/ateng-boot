package io.github.atengk.boot.sample.auditdiff;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 对象级字段变更 Diff 与安全脱敏多控制器离线体验应用启动入口
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootApplication
public class SampleAuditDiffApplication {

    /**
     * 启动离线体验示例工程
     *
     * @param args 命令行启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(SampleAuditDiffApplication.class, args);
    }
}
