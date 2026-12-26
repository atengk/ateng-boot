package io.github.atengk.boot.sample.redis.service;

import io.github.atengk.boot.redis.bloom.RedisBloomFilter;
import io.github.atengk.boot.redis.cache.template.RedisCacheTemplate;
import io.github.atengk.boot.sample.redis.model.BloomFilterMetricsVO;
import io.github.atengk.boot.sample.redis.model.ProductVO;
import io.github.atengk.boot.sample.redis.model.cache.SysDictVO;
import io.github.atengk.boot.sample.redis.model.cache.UserProfileVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 缓存防卫与两级缓存场景服务
 * 演示 RedisCacheTemplate 缓存防穿透/防击穿/批量防 N+1、Spring Cache @Cacheable 两级缓存与分布式布隆过滤器
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CacheScenarioService {

    private final RedisCacheTemplate redisCacheTemplate;
    private final RedisBloomFilter redisBloomFilter;

    private final AtomicInteger dbQueryCount = new AtomicInteger(0);

    private static final Map<Long, ProductVO> MOCK_PRODUCT_DB = Map.of(
            1001L, new ProductVO(1001L, "iPhone 16 Pro", new BigDecimal("7999.00"), 50),
            1002L, new ProductVO(1002L, "MacBook Pro M4", new BigDecimal("12999.00"), 20),
            1003L, new ProductVO(1003L, "AirPods Pro 2", new BigDecimal("1899.00"), 100)
    );

    /**
     * 单级系统字典缓存查询（显式指定 cacheManager = "redisCacheManager"，个性化 TTL 隔离）
     *
     * @param dictCode 字典编码
     * @return 字典 VO
     */
    @Cacheable(cacheNames = "sys-dict", key = "#dictCode", cacheManager = "redisCacheManager")
    public SysDictVO getSysDict(String dictCode) {
        dbQueryCount.incrementAndGet();
        log.info("[CacheScenario] 单级字典缓存未命中，回源模拟数据库: dictCode={}", dictCode);
        return SysDictVO.builder()
                .dictCode(dictCode)
                .dictName("字典_" + dictCode)
                .dictValue("VAL_" + dictCode)
                .sortOrder(1)
                .build();
    }

    /**
     * 单级泛型列表字典缓存查询（验证 SafeCacheEnvelopeSerializer 无 @class 泛型 List 反序列化零 ClassCastException）
     *
     * @param group 字典分组标识
     * @return 字典项列表
     */
    @Cacheable(cacheNames = "sys-dict", key = "'list:' + #group", cacheManager = "redisCacheManager")
    public List<SysDictVO> getSysDictList(String group) {
        dbQueryCount.incrementAndGet();
        log.info("[CacheScenario] 泛型列表字典缓存未命中，回源模拟数据库: group={}", group);
        return List.of(
                SysDictVO.builder().dictCode(group + "_1").dictName("分组项1_" + group).dictValue("1").sortOrder(1).build(),
                SysDictVO.builder().dictCode(group + "_2").dictName("分组项2_" + group).dictValue("2").sortOrder(2).build()
        );
    }

    /**
     * 淘汰单级系统字典缓存
     *
     * @param dictCode 字典编码
     */
    @CacheEvict(cacheNames = "sys-dict", key = "#dictCode", cacheManager = "redisCacheManager")
    public void evictSysDict(String dictCode) {
        log.info("[CacheScenario] 淘汰单级字典缓存: dictCode={}", dictCode);
    }

    /**
     * 单商品安全查询（通过 RedisCacheTemplate 防穿透、防击穿、防雪崩）
     *
     * @param productId 商品 ID
     * @return 商品详情（若不存在返回 null，底层写入短 TTL 空哨兵）
     */
    public ProductVO getProduct(Long productId) {
        return redisCacheTemplate.getOrLoad(
                "product:" + productId,
                ProductVO.class,
                key -> {
                    dbQueryCount.incrementAndGet();
                    log.info("[CacheScenario] 缓存未命中，回源模拟数据库查询: productId={}", productId);
                    return MOCK_PRODUCT_DB.get(productId);
                }
        );
    }

    /**
     * 批量商品安全查询（通过 RedisCacheTemplate MGET + 排序锁 + 批量加载防 N+1）
     *
     * @param productIds 商品 ID 列表
     * @return 商品映射 Map
     */
    public Map<Long, ProductVO> batchGetProducts(List<Long> productIds) {
        return redisCacheTemplate.batchGetOrLoad(
                productIds,
                id -> "product:" + id,
                ProductVO.class,
                missingIds -> {
                    dbQueryCount.incrementAndGet();
                    log.info("[CacheScenario] 批量缓存未命中，单次批量回源模拟数据库: missingCount={}", missingIds.size());
                    Map<Long, ProductVO> result = new LinkedHashMap<>();
                    for (Long id : missingIds) {
                        ProductVO p = MOCK_PRODUCT_DB.get(id);
                        if (p != null) {
                            result.put(id, p);
                        }
                    }
                    return result;
                }
        );
    }

    /**
     * 清理指定商品缓存
     *
     * @param productId 商品 ID
     */
    public void evictProduct(Long productId) {
        redisCacheTemplate.evict("product:" + productId);
        log.info("[CacheScenario] 已驱逐商品缓存: productId={}", productId);
    }

    /**
     * 事务提交后延迟驱逐商品缓存（无活跃事务时平滑降级立即驱逐）
     *
     * @param productId 商品 ID
     */
    public void evictProductAfterCommit(Long productId) {
        redisCacheTemplate.evictAfterCommit("product:" + productId);
        log.info("[CacheScenario] 已注册事务提交后商品缓存驱逐: productId={}", productId);
    }

    /**
     * 基于 Spring Cache @Cacheable 两级缓存查询用户档案 VO
     *
     * @param userId 用户 ID
     * @return 用户档案 VO
     */
    @Cacheable(cacheNames = "user-profile", key = "#userId")
    public UserProfileVO getUserProfileVO(Long userId) {
        dbQueryCount.incrementAndGet();
        log.info("[CacheScenario] 两级缓存未命中，执行模拟数据库查询: userId={}", userId);
        return UserProfileVO.builder()
                .userId(userId)
                .username("user_" + userId)
                .membershipTier("VIP")
                .points(1000)
                .build();
    }

    /**
     * 基于 Spring Cache @Cacheable 两级缓存查询用户档案（兼容存量单测）
     *
     * @param userId 用户 ID
     * @return 档案角色
     */
    @Cacheable(cacheNames = "user-profile-legacy", key = "#userId")
    public String getUserProfile(Long userId) {
        dbQueryCount.incrementAndGet();
        log.info("[CacheScenario] 两级缓存未命中，执行模拟数据库查询: userId={}", userId);
        return "Role_VIP_" + userId;
    }

    /**
     * 淘汰指定用户档案两级缓存 (@CacheEvict)
     *
     * @param userId 用户 ID
     */
    @CacheEvict(cacheNames = {"user-profile", "user-profile-legacy"}, key = "#userId")
    public void evictUserProfile(Long userId) {
        log.info("[CacheScenario] 淘汰用户档案两级缓存: userId={}", userId);
    }

    /**
     * 清空用户档案全量两级缓存 (@CacheEvict allEntries = true)
     */
    @CacheEvict(cacheNames = {"user-profile", "user-profile-legacy"}, allEntries = true)
    public void clearUserProfileCache() {
        log.info("[CacheScenario] 清空用户档案全量两级缓存");
    }

    /**
     * 将用户添加至黑名单布隆过滤器
     *
     * @param userId 用户 ID
     * @return 是否添加成功
     */
    public boolean addBlacklist(String userId) {
        boolean added = redisBloomFilter.add("user-blacklist", userId);
        log.info("[CacheScenario] 添加用户至布隆黑名单: userId={}, added={}", userId, added);
        return added;
    }

    /**
     * 判定用户是否可能处于黑名单中
     *
     * @param userId 用户 ID
     * @return 是否处于黑名单
     */
    public boolean checkBlacklist(String userId) {
        boolean inBlacklist = redisBloomFilter.contains("user-blacklist", userId);
        log.info("[CacheScenario] 检测用户是否在布隆黑名单: userId={}, exists={}", userId, inBlacklist);
        return inBlacklist;
    }

    /**
     * 双槽原子重建扩容黑名单布隆过滤器（零停机平滑切换）
     *
     * @param seedUserIds 全量历史黑名单种子集合
     * @return 成功写入新槽位的元素数量
     */
    public long rebuildBlacklist(List<String> seedUserIds) {
        long inserted = redisBloomFilter.rebuild("user-blacklist", 100_000L, 0.01, seedUserIds);
        log.info("[CacheScenario] 黑名单布隆过滤器双槽原子重建完成: inserted={}", inserted);
        return inserted;
    }

    /**
     * 获取黑名单布隆过滤器监控指标
     *
     * @return 指标 VO
     */
    public BloomFilterMetricsVO getBlacklistMetrics() {
        return BloomFilterMetricsVO.builder()
                .filterName("user-blacklist")
                .count(redisBloomFilter.count("user-blacklist"))
                .expectedInsertions(redisBloomFilter.getExpectedInsertions("user-blacklist"))
                .usageRate(redisBloomFilter.getUsageRate("user-blacklist"))
                .falseProbability(redisBloomFilter.getFalseProbability("user-blacklist"))
                .overCapacity(redisBloomFilter.isOverCapacity("user-blacklist", 0.8))
                .build();
    }

    public int getDbQueryCount() {
        return dbQueryCount.get();
    }

    public void resetDbQueryCount() {
        dbQueryCount.set(0);
    }
}
