package io.github.atengk.boot.satoken.util;

import cn.dev33.satoken.dao.SaTokenDao;
import io.github.atengk.boot.satoken.dao.SaTokenRedisDao;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.function.UnaryOperator;

/**
 * 临时业务令牌 Redis Lua 原子消费辅助桥接（包级隔离可选 {@code spring-data-redis} 依赖）
 *
 * @author Ateng
 * @since 2026-12-09
 */
final class TempTokenRedisSupport {

    private static final DefaultRedisScript<String> CONSUME_SCRIPT = createConsumeScript();

    private TempTokenRedisSupport() {
    }

    private static DefaultRedisScript<String> createConsumeScript() {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setScriptText("""
                local val = redis.call('GET', KEYS[1])
                if val then
                    redis.call('DEL', KEYS[1])
                    return val
                end
                return nil
                """);
        script.setResultType(String.class);
        return script;
    }

    static boolean isSaTokenRedisDao(SaTokenDao dao) {
        return dao instanceof SaTokenRedisDao;
    }

    static String getAndDeleteFromDao(SaTokenDao dao, String saveKey) {
        return ((SaTokenRedisDao) dao).getAndDelete(saveKey);
    }

    static UnaryOperator<String> createConsumer(StringRedisTemplate template) {
        return key -> template.execute(CONSUME_SCRIPT, Collections.singletonList(key));
    }
}
