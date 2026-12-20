package io.github.atengk.boot.sample.mybatisplus;

import com.baomidou.mybatisplus.core.MybatisPlusVersion;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MyBatis-Plus 样例应用上下文加载自验
 *
 * @author Ateng
 * @since 2026-10-19
 */
@SpringBootTest
class SampleMybatisPlusApplicationTest {

    @Test
    void contextLoads() {
        assertThat(MybatisPlusVersion.getVersion())
                .isNotNull()
                .isNotBlank()
                .isNotEqualTo("null");
    }
}
