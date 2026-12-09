package io.github.atengk.boot.sample.notification.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.notification.model.NotificationSendResult;
import io.github.atengk.boot.sample.notification.dto.BroadcastRequest;
import io.github.atengk.boot.sample.notification.dto.ChannelSwitchRequest;
import io.github.atengk.boot.sample.notification.dto.DirectChannelSendRequest;
import io.github.atengk.boot.sample.notification.dto.FailoverDemoRequest;
import io.github.atengk.boot.sample.notification.dto.TemplateMessageRequest;
import io.github.atengk.boot.sample.notification.service.NotificationScenarioService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 协同通知渠道拓扑治理与高可用容灾场景控制器
 * 聚焦线程级动态切源发信、动态模板插值渲染与主备渠道顺延故障转移（Cascade Failover）
 *
 * @author Ateng
 * @since 2026-11-10
 */
@Slf4j
@RestController
@RequestMapping("/sample/notification/channel")
@RequiredArgsConstructor
public class NotificationChannelController {

    private final NotificationScenarioService notificationService;

    /**
     * 演示 NotificationContextHolder 线程级动态切源发信
     *
     * @param request 动态切源请求
     * @return 强类型发信结果契约
     */
    @PostMapping("/switch")
    public Result<NotificationSendResult> switchChannel(@Valid @RequestBody ChannelSwitchRequest request) {
        log.info("协同通知: 触发线程级动态切源发信 [targetChannel={}]", request.getTargetChannel());
        NotificationSendResult result = notificationService.sendWithSwitchedChannel(request);
        return Result.success(result);
    }

    /**
     * 动态模板变量渲染发信演示
     *
     * @param request 模板发信请求
     * @return 强类型发信结果契约
     */
    @PostMapping("/template")
    public Result<NotificationSendResult> sendTemplate(@Valid @RequestBody TemplateMessageRequest request) {
        log.info("协同通知: 触发动态模板渲染发信 [channel={}, template={}]", request.getChannel(), request.getTemplateContent());
        NotificationSendResult result = notificationService.sendTemplate(request);
        return Result.success(result);
    }

    /**
     * 演示主备渠道顺延故障转移（Cascade Failover）
     *
     * @param request 故障转移演示请求
     * @return 实际执行发信的结果（包含顺延成功的最终备用渠道与平台）
     */
    @PostMapping("/failover")
    public Result<NotificationSendResult> sendWithFailover(@Valid @RequestBody FailoverDemoRequest request) {
        log.info("协同通知: 触发主备渠道顺延故障转移发信 [primaryChannel={}]", request.getPrimaryChannel());
        NotificationSendResult result = notificationService.sendWithFailover(request);
        return Result.success(result);
    }

    /**
     * 演示多渠道并发广播通知与单点故障隔离
     *
     * @param request 广播通知请求传输对象
     * @return 按渠道顺序排列的发送结果映射（局部失败隔离，不影响其余渠道）
     */
    @PostMapping("/broadcast")
    public Result<Map<String, NotificationSendResult>> sendBroadcast(@Valid @RequestBody BroadcastRequest request) {
        log.info("协同通知: 触发多渠道并发广播发信 [channels={}, async={}]", request.getChannels(), request.isAsync());
        Map<String, NotificationSendResult> results = notificationService.sendBroadcast(request);
        return Result.success(results);
    }

    /**
     * 演示保存入库前直传临时 NotificationChannel 对象进行连通性试发（零注册表污染）
     *
     * @param request 临时渠道试发请求
     * @return 强类型发信结果契约
     */
    @PostMapping("/direct-test")
    public Result<NotificationSendResult> sendDirectTest(@Valid @RequestBody DirectChannelSendRequest request) {
        log.info("协同通知: 触发临时 NotificationChannel 直发连通性测试 [platform={}, async={}]",
                request.getPlatform(), request.isAsync());
        NotificationSendResult result = notificationService.sendDirectTest(request);
        return Result.success(result);
    }

    /**
     * 演示主动驱逐动态渠道缓存（支持单渠道与全量动态缓存驱逐，同步清理定制客户端及集群节点）
     *
     * @param channelName 待驱逐动态渠道名称（不传时全量清空动态缓存）
     * @return 驱逐后剩余动态缓存条目数
     */
    @PostMapping("/evict")
    public Result<Integer> evictChannelCache(@RequestParam(required = false) String channelName) {
        log.info("协同通知: 触发动态渠道缓存热驱逐 [channelName={}]", channelName);
        int remaining = notificationService.evictDynamicChannelCache(channelName);
        return Result.success(remaining);
    }
}
