# ateng-boot-sample-redis 分布式协同与缓存场景体验工程

> 专注于演示与自验 `ateng-boot-redis` 核心特性在真实业务场景下的开箱使用。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleRedisApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-redis
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 离线高保真内存仿真桩（`SampleInMemoryRedisConfig` 基于纯 JDK 动态代理实现，零 Mockito 生产依赖，完整仿真 1-RTT 连续令牌桶 Lua、持有者令牌幂等 CAS、可过期租约信号量、栅栏锁、延时队列/死信与布隆双槽重建），无需外部依赖即可秒级启动运行与 100% 跑通测试；
- **Local 真实模式**：若需连接真实物理 Redis 中间件，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实连接信息（保留 `spring.config.activate.on-profile: local`），激活 `local` Profile 启动即可直连测试（该文件已被 `.gitignore` 忽略，CI 零凭据风险）。

---

## 3. 核心 Controller 接口与一键体验

应用启动后，可通过以下 cURL 命令或 HTTP 客户端直接发起调用体验：

| 功能场景 | Controller 类 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- | :--- |
| **添加/更新购物车商品 (Hash)** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/cart/items` | `curl -X POST "http://localhost:8080/sample/redis/ops/cart/items" -H "Content-Type: application/json" -d '{"userId":"user_1001","skuId":"SKU_IPHONE_16","skuName":"iPhone 16 Pro","quantity":2,"price":7999.00}'` |
| **查询购物车明细 (Hash)** | `RedisOpsAndScriptController` | `GET /sample/redis/ops/cart/{userId}` | `curl "http://localhost:8080/sample/redis/ops/cart/user_1001"` |
| **删除购物车商品 (Hash)** | `RedisOpsAndScriptController` | `DELETE /sample/redis/ops/cart/{userId}/items/{skuId}` | `curl -X DELETE "http://localhost:8080/sample/redis/ops/cart/user_1001/items/SKU_IPHONE_16"` |
| **更新商品热度积分 (ZSet)** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/rank/score` | `curl -X POST "http://localhost:8080/sample/redis/ops/rank/score" -H "Content-Type: application/json" -d '{"productId":"PROD_1001","productName":"华为 Mate 70 Pro","deltaScore":15.5}'` |
| **查询热销榜 Top N (ZSet)** | `RedisOpsAndScriptController` | `GET /sample/redis/ops/rank/top` | `curl "http://localhost:8080/sample/redis/ops/rank/top?limit=10"` |
| **安全游标扫描 (SCAN)** | `RedisOpsAndScriptController` | `GET /sample/redis/ops/keys/scan` | `curl "http://localhost:8080/sample/redis/ops/keys/scan?pattern=sample:cart:*&count=50"` |
| **非阻塞模式批量清理 (SCAN+UNLINK)** | `RedisOpsAndScriptController` | `DELETE /sample/redis/ops/keys/pattern` | `curl -X DELETE "http://localhost:8080/sample/redis/ops/keys/pattern?pattern=sample:temp:*&count=100"` |
| **Pipeline 批量预热** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/pipeline/warmup` | `curl -X POST "http://localhost:8080/sample/redis/ops/pipeline/warmup" -H "Content-Type: application/json" -d '{"stockMap":{"SKU_1001":100,"SKU_1002":200}}'` |
| **原子核销优惠券 (Classpath Lua)** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/coupon/deduct` | `curl -X POST "http://localhost:8080/sample/redis/ops/coupon/deduct" -H "Content-Type: application/json" -d '{"couponId":"CPN_20261226","deductCount":1}'` |
| **纯字符串参数执行 Lua** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/script/string-args` | `curl -X POST "http://localhost:8080/sample/redis/ops/script/string-args?key=sample:script:echo&payload=ATENG_LUA_OK"` |
| **跨天自重置流水号** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/seq/daily` | `curl -X POST "http://localhost:8080/sample/redis/ops/seq/daily?prefix=ORD&width=6"` |
| **CAS 精确字符串水位更新** | `RedisOpsAndScriptController` | `POST /sample/redis/ops/watermark/cas` | `curl -X POST "http://localhost:8080/sample/redis/ops/watermark/cas" -H "Content-Type: application/json" -d '{"key":"stock_watermark","expect":0,"update":100}'` |
| **秒杀库存扣减 (可重入锁)** | `RedisLockController` | `POST /sample/redis/lock/deduct-stock` | `curl -X POST "http://localhost:8080/sample/redis/lock/deduct-stock" -H "Content-Type: application/json" -d '{"productId":1001,"count":5}'` |
| **跨服务订单重入结算 (可重入锁)** | `RedisLockController` | `POST /sample/redis/lock/order-settle-reentrant` | `curl -X POST "http://localhost:8080/sample/redis/lock/order-settle-reentrant" -H "Content-Type: application/json" -d '{"orderId":"ORD_SETTLE_1001","productId":1001,"quantity":2}'` |
| **促销规则更新 (排他写锁)** | `RedisLockController` | `POST /sample/redis/lock/promotion-rule` | `curl -X POST "http://localhost:8080/sample/redis/lock/promotion-rule" -H "Content-Type: application/json" -d '{"ruleId":"RULE_VIP_88","ruleName":"VIP专享八折券","discountRate":0.80}'` |
| **促销规则查询 (共享读锁)** | `RedisLockController` | `GET /sample/redis/lock/promotion-rule/{ruleId}` | `curl "http://localhost:8080/sample/redis/lock/promotion-rule/RULE_VIP_88"` |
| **排队抢占名额 (公平锁)** | `RedisLockController` | `POST /sample/redis/lock/fair-quota/acquire` | `curl -X POST "http://localhost:8080/sample/redis/lock/fair-quota/acquire" -H "Content-Type: application/json" -d '{"activityId":"ACT_FAIR_99","userId":"USER_001"}'` |
| **组合套餐扣减 (MultiLock)** | `RedisLockController` | `POST /sample/redis/lock/multi-sku/deduct` | `curl -X POST "http://localhost:8080/sample/redis/lock/multi-sku/deduct" -H "Content-Type: application/json" -d '{"comboId":"COMBO_PHONE_WATCH","productIds":[1001,1002],"quantity":1}'` |
| **争锁超时排队降级 (Fallback)** | `RedisLockController` | `POST /sample/redis/lock/try-acquire-fallback` | `curl -X POST "http://localhost:8080/sample/redis/lock/try-acquire-fallback" -H "Content-Type: application/json" -d '{"resourceId":"hot_goods_1"}'` |
| **静态门面加锁 (RedisLockUtil)** | `RedisLockController` | `POST /sample/redis/lock/static-lock` | `curl -X POST "http://localhost:8080/sample/redis/lock/static-lock" -H "Content-Type: application/json" -d '{"resourceId":"daily_report"}'` |
| **栅栏锁受保护写入 (Fenced Token)** | `RedisLockController` | `POST /sample/redis/lock/fenced-write` | `curl -X POST "http://localhost:8080/sample/redis/lock/fenced-write" -H "Content-Type: application/json" -d '{"resourceId":"ledger:acct:001"}'` |
| **短临界区自旋锁校验 (SPIN)** | `RedisLockController` | `POST /sample/redis/lock/spin-check` | `curl -X POST "http://localhost:8080/sample/redis/lock/spin-check" -H "Content-Type: application/json" -d '{"resourceId":"hot:quota:001"}'` |
| **锁运行态诊断探针 (isLocked/TTL)** | `RedisLockController` | `GET /sample/redis/lock/status/{resourceId}` | `curl "http://localhost:8080/sample/redis/lock/status/1001"` |
| **支付异步通知防重入账 (幂等)** | `RedisIdempotentController` | `POST /sample/redis/idempotent/payment/notify` | `curl -X POST "http://localhost:8080/sample/redis/idempotent/payment/notify" -H "Content-Type: application/json" -d '{"paymentNo":"PAY_20261226_001","orderId":"ORD_1001","amount":99.00,"payStatus":"SUCCESS"}'` |
| **重复请求安全结果重放 (REPLAY_RESULT)** | `RedisIdempotentController` | `POST /sample/redis/idempotent/payment/replay-notify` | `curl -X POST "http://localhost:8080/sample/redis/idempotent/payment/replay-notify" -H "Content-Type: application/json" -d '{"paymentNo":"PAY_REPLAY_001","orderId":"ORD_1002","amount":188.00,"payStatus":"SUCCESS"}'` |
| **瞬时故障自愈重试 (CAS 释放凭据)** | `RedisIdempotentController` | `POST /sample/redis/idempotent/payment/simulate-failure-retry` | `curl -X POST "http://localhost:8080/sample/redis/idempotent/payment/simulate-failure-retry" -H "Content-Type: application/json" -d '{"paymentNo":"PAY_20261226_002","amount":199.00,"shouldFail":false}'` |
| **编程式退款核销 (幂等模板)** | `RedisIdempotentController` | `POST /sample/redis/idempotent/refund/template` | `curl -X POST "http://localhost:8080/sample/redis/idempotent/refund/template" -H "Content-Type: application/json" -d '{"refundNo":"REFUND_001","refundAmount":50.00,"reason":"七天无理由"}'` |
| **静态门面退款核销 (幂等静态)** | `RedisIdempotentController` | `POST /sample/redis/idempotent/refund/static` | `curl -X POST "http://localhost:8080/sample/redis/idempotent/refund/static" -H "Content-Type: application/json" -d '{"refundNo":"REFUND_002","refundAmount":80.00,"reason":"降价补差"}'` |
| **外部征信在途并发管控 (租约信号量)** | `RedisTrafficController` | `POST /sample/redis/traffic/semaphore/credit-check` | `curl -X POST "http://localhost:8080/sample/redis/traffic/semaphore/credit-check" -H "Content-Type: application/json" -d '{"idCard":"110101199003072345","customerName":"张三"}'` |
| **声明式租约信号量征信 (@RedisSemaphore)** | `RedisTrafficController` | `POST /sample/redis/traffic/semaphore/declarative-check` | `curl -X POST "http://localhost:8080/sample/redis/traffic/semaphore/declarative-check" -H "Content-Type: application/json" -d '{"idCard":"110101199003072345","customerName":"张三"}'` |
| **静态门面征信评估 (信号量)** | `RedisTrafficController` | `POST /sample/redis/traffic/semaphore/static-check` | `curl -X POST "http://localhost:8080/sample/redis/traffic/semaphore/static-check" -H "Content-Type: application/json" -d '{"idCard":"110101199003072345","customerName":"张三"}'` |
| **动态调整信号量配额** | `RedisTrafficController` | `POST /sample/redis/traffic/semaphore/permits/reset` | `curl -X POST "http://localhost:8080/sample/redis/traffic/semaphore/permits/reset" -H "Content-Type: application/json" -d '{"semaphoreName":"sem:credit:eval","newPermits":20}'` |
| **动态缩减信号量配额** | `RedisTrafficController` | `POST /sample/redis/traffic/semaphore/permits/reduce` | `curl -X POST "http://localhost:8080/sample/redis/traffic/semaphore/permits/reduce?semaphoreName=sem:credit:eval&permits=5"` |
| **查询信号量剩余配额** | `RedisTrafficController` | `GET /sample/redis/traffic/semaphore/permits/{name}` | `curl "http://localhost:8080/sample/redis/traffic/semaphore/permits/sem:credit:eval"` |
| **1-RTT 连续令牌桶流控 (RateLimitResult)** | `RedisTrafficController` | `POST /sample/redis/traffic/rate-limit/token-bucket` | `curl -X POST "http://localhost:8080/sample/redis/traffic/rate-limit/token-bucket" -H "Content-Type: application/json" -d '{"apiKey":"app_gateway_order","rate":10,"intervalSeconds":1}'` |
| **声明式方法级限流 (@RedisRateLimit)** | `RedisTrafficController` | `POST /sample/redis/traffic/rate-limit/declarative` | `curl -X POST "http://localhost:8080/sample/redis/traffic/rate-limit/declarative?apiKey=order:create"` |
| **重置令牌桶限流配置** | `RedisTrafficController` | `POST /sample/redis/traffic/rate-limit/token-bucket/reset` | `curl -X POST "http://localhost:8080/sample/redis/traffic/rate-limit/token-bucket/reset" -H "Content-Type: application/json" -d '{"apiKey":"app_gateway_order"}'` |
| **短信滑动窗口防刷 (服务端时钟 ZSet)** | `RedisTrafficController` | `POST /sample/redis/traffic/rate-limit/sms-sliding-window` | `curl -X POST "http://localhost:8080/sample/redis/traffic/rate-limit/sms-sliding-window" -H "Content-Type: application/json" -d '{"phoneNumber":"13800138000","windowSeconds":60,"maxAttempts":5}'` |
| **单级系统字典缓存查询** | `RedisCacheController` | `GET /sample/redis/cache/dict/{code}` | `curl "http://localhost:8080/sample/redis/cache/dict/GENDER"` |
| **单级泛型列表字典查询 (无 `@class` 信封)** | `RedisCacheController` | `GET /sample/redis/cache/dict/list/{group}` | `curl "http://localhost:8080/sample/redis/cache/dict/list/ORDER_STATUS"` |
| **单级系统字典缓存驱逐** | `RedisCacheController` | `DELETE /sample/redis/cache/dict/{code}` | `curl -X DELETE "http://localhost:8080/sample/redis/cache/dict/GENDER"` |
| **单商品安全防卫查询 (单飞+DCL+防穿透)** | `RedisCacheController` | `GET /sample/redis/cache/product/{id}` | `curl "http://localhost:8080/sample/redis/cache/product/1001"` |
| **批量商品安全查询 (MGET 分片防 N+1)** | `RedisCacheController` | `POST /sample/redis/cache/products/batch` | `curl -X POST "http://localhost:8080/sample/redis/cache/products/batch" -H "Content-Type: application/json" -d '[1001, 1002]'` |
| **驱逐商品缓存** | `RedisCacheController` | `DELETE /sample/redis/cache/product/{id}` | `curl -X DELETE "http://localhost:8080/sample/redis/cache/product/1001"` |
| **事务提交后驱逐商品缓存 (evictAfterCommit)** | `RedisCacheController` | `POST /sample/redis/cache/product/{id}/evict-after-commit` | `curl -X POST "http://localhost:8080/sample/redis/cache/product/1001/evict-after-commit"` |
| **用户档案两级缓存查询 (L1+L2)** | `RedisCacheController` | `GET /sample/redis/cache/user-profile/{userId}` | `curl "http://localhost:8080/sample/redis/cache/user-profile/1001"` |
| **驱逐用户两级缓存 (广播失效)** | `RedisCacheController` | `DELETE /sample/redis/cache/user-profile/{userId}` | `curl -X DELETE "http://localhost:8080/sample/redis/cache/user-profile/1001"` |
| **加入黑名单布隆过滤器** | `RedisCacheController` | `POST /sample/redis/cache/blacklist/{userId}` | `curl -X POST "http://localhost:8080/sample/redis/cache/blacklist/risk_user_99"` |
| **布隆过滤器存在性核验** | `RedisCacheController` | `GET /sample/redis/cache/blacklist/check/{userId}` | `curl "http://localhost:8080/sample/redis/cache/blacklist/check/risk_user_99"` |
| **布隆过滤器容量与预警指标** | `RedisCacheController` | `GET /sample/redis/cache/blacklist/metrics` | `curl "http://localhost:8080/sample/redis/cache/blacklist/metrics"` |
| **布隆过滤器双槽原子重建扩容** | `RedisCacheController` | `POST /sample/redis/cache/blacklist/rebuild` | `curl -X POST "http://localhost:8080/sample/redis/cache/blacklist/rebuild" -H "Content-Type: application/json" -d '["risk_user_1","risk_user_2"]'` |
| **投递订单延时取消任务 (支持 taskId)** | `RedisDelayQueueController` | `POST /sample/redis/delay-queue/order/cancel/send` | `curl -X POST "http://localhost:8080/sample/redis/delay-queue/order/cancel/send" -H "Content-Type: application/json" -d '{"orderId":"ORD_DELAY_001","taskId":"TASK_001","delaySeconds":15,"reason":"未支付超时自动取消"}'` |
| **事务提交后投递延时任务 (offerAfterCommit)** | `RedisDelayQueueController` | `POST /sample/redis/delay-queue/order/cancel/send-after-commit` | `curl -X POST "http://localhost:8080/sample/redis/delay-queue/order/cancel/send-after-commit" -H "Content-Type: application/json" -d '{"orderId":"ORD_DELAY_002","delaySeconds":15,"reason":"事务提交后自动关单"}'` |
| **O(1) 墓碑撤销延时任务 (cancelByTaskId)** | `RedisDelayQueueController` | `POST /sample/redis/delay-queue/order/cancel/revoke` | `curl -X POST "http://localhost:8080/sample/redis/delay-queue/order/cancel/revoke?taskId=TASK_001"` |
| **查询已消费订单取消记录** | `RedisDelayQueueController` | `GET /sample/redis/delay-queue/order/cancel/consumed` | `curl "http://localhost:8080/sample/redis/delay-queue/order/cancel/consumed"` |
| **投递毒丸订单触发非阻塞退避死信演练** | `RedisDelayQueueController` | `POST /sample/redis/delay-queue/order/cancel/send-poison` | `curl -X POST "http://localhost:8080/sample/redis/delay-queue/order/cancel/send-poison?orderId=POISON_ORD_999"` |
| **查询延时死信积压统计** | `RedisDelayQueueController` | `GET /sample/redis/delay-queue/dead-letter/count` | `curl "http://localhost:8080/sample/redis/delay-queue/dead-letter/count"` |
| **拉取延时死信消息 (运维探针)** | `RedisDelayQueueController` | `GET /sample/redis/delay-queue/dead-letter/poll` | `curl "http://localhost:8080/sample/redis/delay-queue/dead-letter/poll"` |
| **批量非破坏检视延时死信 (1-RTT range)** | `RedisDelayQueueController` | `GET /sample/redis/delay-queue/dlq/peek` | `curl "http://localhost:8080/sample/redis/delay-queue/dlq/peek?limit=10"` |
| **受控重放延时队列死信** | `RedisDelayQueueController` | `POST /sample/redis/delay-queue/dlq/replay` | `curl -X POST "http://localhost:8080/sample/redis/delay-queue/dlq/replay?count=1&delaySeconds=0"` |
| **清空延时队列死信消息** | `RedisDelayQueueController` | `DELETE /sample/redis/delay-queue/dead-letter/clear` | `curl -X DELETE "http://localhost:8080/sample/redis/delay-queue/dead-letter/clear"` |
| **查询延时队列 SPI 告警快照** | `RedisDelayQueueController` | `GET /sample/redis/delay-queue/alerts` | `curl "http://localhost:8080/sample/redis/delay-queue/alerts"` |
| **模板门面投递订单流事件** | `RedisStreamController` | `POST /sample/redis/stream/events/template` | `curl -X POST "http://localhost:8080/sample/redis/stream/events/template" -H "Content-Type: application/json" -d '{"orderId":"ORD_STREAM_001","eventType":"ORDER_CREATED","amount":199.00}'` |
| **静态门面投递订单流事件** | `RedisStreamController` | `POST /sample/redis/stream/events/static` | `curl -X POST "http://localhost:8080/sample/redis/stream/events/static" -H "Content-Type: application/json" -d '{"orderId":"ORD_STREAM_002","eventType":"ORDER_PAID","amount":88.50}'` |
| **事务提交后投递流事件 (sendAfterCommit)** | `RedisStreamController` | `POST /sample/redis/stream/events/after-commit` | `curl -X POST "http://localhost:8080/sample/redis/stream/events/after-commit" -H "Content-Type: application/json" -d '{"orderId":"ORD_STREAM_003","eventType":"ORDER_SHIPPED","amount":299.00}'` |
| **查询 Stream 长度与消费组概览 (XINFO)** | `RedisStreamController` | `GET /sample/redis/stream/info` | `curl "http://localhost:8080/sample/redis/stream/info"` |
| **清理僵尸消费者 (DELCONSUMER)** | `RedisStreamController` | `DELETE /sample/redis/stream/consumers/{consumerName}` | `curl -X DELETE "http://localhost:8080/sample/redis/stream/consumers/orphan-recover-worker"` |
| **查询消费组已消费事件记录** | `RedisStreamController` | `GET /sample/redis/stream/consumed` | `curl "http://localhost:8080/sample/redis/stream/consumed"` |
| **查询待决消息概要统计 (XPENDING)** | `RedisStreamController` | `GET /sample/redis/stream/pending/summary` | `curl "http://localhost:8080/sample/redis/stream/pending/summary"` |
| **查询待决消息明细列表 (XPENDING)** | `RedisStreamController` | `GET /sample/redis/stream/pending/messages` | `curl "http://localhost:8080/sample/redis/stream/pending/messages?count=10"` |
| **自动认领 PEL 孤儿待决消息** | `RedisStreamController` | `POST /sample/redis/stream/pending/claim` | `curl -X POST "http://localhost:8080/sample/redis/stream/pending/claim?newConsumer=consumer-standby-01&minIdleSeconds=60&count=10"` |
| **显式指派认领待决消息 (XCLAIM)** | `RedisStreamController` | `POST /sample/redis/stream/claim` | `curl -X POST "http://localhost:8080/sample/redis/stream/claim" -H "Content-Type: application/json" -d '{"stream":"stream:order:events","group":"group:order:processor","newConsumer":"consumer-standby-01","minIdleSeconds":60,"recordIds":["1700000000000-0"]}'` |
| **定长修剪裁剪 Stream 长度 (XTRIM)** | `RedisStreamController` | `POST /sample/redis/stream/trim` | `curl -X POST "http://localhost:8080/sample/redis/stream/trim" -H "Content-Type: application/json" -d '{"stream":"stream:order:events","maxLen":100}'` |
| **投递毒丸 Stream 事件演练** | `RedisStreamController` | `POST /sample/redis/stream/events/poison` | `curl -X POST "http://localhost:8080/sample/redis/stream/events/poison?orderId=POISON_STREAM_999"` |
| **非破坏检视死信流清单 (强类型 VO)** | `RedisStreamController` | `GET /sample/redis/stream/dlq/peek` | `curl "http://localhost:8080/sample/redis/stream/dlq/peek?count=10"` |
| **受控重放 Stream 死信消息 (游标防阻塞)** | `RedisStreamController` | `POST /sample/redis/stream/dlq/replay` | `curl -X POST "http://localhost:8080/sample/redis/stream/dlq/replay?count=1"` |
| **查询 Stream SPI 告警快照** | `RedisStreamController` | `GET /sample/redis/stream/alerts` | `curl "http://localhost:8080/sample/redis/stream/alerts"` |
| **广播全站系统维护公告** | `RedisPubSubController` | `POST /sample/redis/pubsub/broadcast/notice` | `curl -X POST "http://localhost:8080/sample/redis/pubsub/broadcast/notice" -H "Content-Type: application/json" -d '{"noticeId":"NOT_20261226","title":"系统维护通知","content":"系统将于今晚 02:00 进行停机升级","level":"WARN"}'` |
| **事务提交后广播公告 (publishAfterCommit)** | `RedisPubSubController` | `POST /sample/redis/pubsub/broadcast/notice-after-commit` | `curl -X POST "http://localhost:8080/sample/redis/pubsub/broadcast/notice-after-commit" -H "Content-Type: application/json" -d '{"noticeId":"NOT_20261226_AC","title":"事务提交广播","content":"账务变更已落库生效","level":"INFO"}'` |
| **来源信封广播防本机自回环 (ignoreSelf)** | `RedisPubSubController` | `POST /sample/redis/pubsub/broadcast/notice-ignore-self` | `curl -X POST "http://localhost:8080/sample/redis/pubsub/broadcast/notice-ignore-self" -H "Content-Type: application/json" -d '{"noticeId":"NOT_20261226_IS","title":"跨节点同步","content":"仅由集群其他实例消费","level":"INFO"}'` |
| **通配模式系统配置刷新广播** | `RedisPubSubController` | `POST /sample/redis/pubsub/broadcast/system-config` | `curl -X POST "http://localhost:8080/sample/redis/pubsub/broadcast/system-config" -H "Content-Type: application/json" -d '{"eventType":"config_refresh","eventData":"{\"refreshKey\":\"ALL_CACHE\"}"}'` |
| **查询已接收系统公告广播历史** | `RedisPubSubController` | `GET /sample/redis/pubsub/history/notices` | `curl "http://localhost:8080/sample/redis/pubsub/history/notices"` |
| **查询已接收系统通配事件历史** | `RedisPubSubController` | `GET /sample/redis/pubsub/history/system-events` | `curl "http://localhost:8080/sample/redis/pubsub/history/system-events"` |

---

## 4. 全真自动化回归命令

```bash
# 离线双模自洽 + 跨模块回归
mvn test -pl ateng-boot-redis,ateng-boot-samples/ateng-boot-sample-redis,ateng-boot-satoken,ateng-boot-samples/ateng-boot-sample-smoke-test -am -T 1C -nsu -B

# Local 真实物理 Redis 联调回归（需先配置 application-local.yml）
mvn test -pl ateng-boot-samples/ateng-boot-sample-redis -Dspring.profiles.active=local -nsu -B
```

> 详细原理机制、配置清单与扩展定制，请参阅核心 Starter 文档：[ateng-boot-redis README](../../ateng-boot-redis/README.md)。
