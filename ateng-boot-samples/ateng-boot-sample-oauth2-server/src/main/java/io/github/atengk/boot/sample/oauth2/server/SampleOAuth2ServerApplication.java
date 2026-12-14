package io.github.atengk.boot.sample.oauth2.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器全场景自验样例与互操作工程启动类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootApplication
public class SampleOAuth2ServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(SampleOAuth2ServerApplication.class, args);
    }
}
