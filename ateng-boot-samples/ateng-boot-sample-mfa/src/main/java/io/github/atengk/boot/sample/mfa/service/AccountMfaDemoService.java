package io.github.atengk.boot.sample.mfa.service;

import io.github.atengk.boot.mfa.event.MfaTotpVerifiedEvent;
import io.github.atengk.boot.mfa.model.RecoveryCodeMatchResult;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import io.github.atengk.boot.sample.mfa.vo.MfaAuditEventVO;
import io.github.atengk.boot.sample.mfa.vo.RecoveryConsumeVO;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 企业账号安全中心内存演示服务（演示恢复码原子消费与零凭据 MFA 审计事件订阅）
 * <p>
 * 仅保存恢复码 PBKDF2 慢哈希与审计事件摘要，不持久化明文密钥或明文恢复码；
 * 全链路采用 {@link ReentrantLock} 保障 JDK 21+ 虚拟线程安全。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Service
@RequiredArgsConstructor
public class AccountMfaDemoService {

    private static final int MAX_AUDIT_EVENTS = 200;

    private final MfaTemplate mfaTemplate;

    private final ConcurrentHashMap<String, List<String>> accountRecoveryHashes = new ConcurrentHashMap<>();
    private final ReentrantLock recoveryLock = new ReentrantLock();
    private final ReentrantLock auditLock = new ReentrantLock();
    private final Deque<MfaAuditEventVO> auditEvents = new ArrayDeque<>(MAX_AUDIT_EVENTS);

    /**
     * 为指定账户绑定或轮换最新一批恢复码哈希池
     *
     * @param subjectKey  账户主体标识
     * @param hashedCodes 持久化哈希列表
     */
    public void saveRecoveryHashes(String subjectKey, List<String> hashedCodes) {
        if (subjectKey == null || subjectKey.isBlank() || hashedCodes == null) {
            return;
        }
        recoveryLock.lock();
        try {
            accountRecoveryHashes.put(subjectKey.trim(), new ArrayList<>(hashedCodes));
        } finally {
            if (recoveryLock.isHeldByCurrentThread()) {
                recoveryLock.unlock();
            }
        }
    }

    /**
     * 执行单次恢复码核销并在同一锁保护下原子移除已命中的哈希条目
     *
     * @param subjectKey 账户主体标识
     * @param rawCode    待核销的明文恢复码
     * @return {@link RecoveryConsumeVO}
     */
    public RecoveryConsumeVO consumeRecoveryCode(String subjectKey, String rawCode) {
        String normalizedSubject = subjectKey.trim();
        recoveryLock.lock();
        try {
            List<String> hashes = accountRecoveryHashes.get(normalizedSubject);
            if (hashes == null || hashes.isEmpty()) {
                return RecoveryConsumeVO.builder()
                        .consumed(false)
                        .matchedIndex(-1)
                        .remainingCount(0)
                        .needsRehash(false)
                        .build();
            }
            RecoveryCodeMatchResult matchResult = mfaTemplate.matchRecoveryCode(rawCode, hashes);
            if (!matchResult.matched()) {
                return RecoveryConsumeVO.builder()
                        .consumed(false)
                        .matchedIndex(-1)
                        .remainingCount(hashes.size())
                        .needsRehash(false)
                        .build();
            }
            boolean needsRehash = mfaTemplate.needsRecoveryCodeRehash(matchResult.matchedHash());
            hashes.remove(matchResult.matchedIndex());
            return RecoveryConsumeVO.builder()
                    .consumed(true)
                    .matchedIndex(matchResult.matchedIndex())
                    .remainingCount(hashes.size())
                    .needsRehash(needsRehash)
                    .build();
        } finally {
            if (recoveryLock.isHeldByCurrentThread()) {
                recoveryLock.unlock();
            }
        }
    }

    /**
     * 监听零凭据 {@link MfaTotpVerifiedEvent} 领域事件并留存有界审计日志
     *
     * @param event TOTP 正式校验事件
     */
    @EventListener
    public void onTotpVerified(MfaTotpVerifiedEvent event) {
        MfaAuditEventVO record = MfaAuditEventVO.builder()
                .subjectKey(event.getSubjectKey())
                .valid(event.isValid())
                .failureReason(event.getFailureReason())
                .matchedStep(event.getMatchedStep())
                .stepDrift(event.getStepDrift())
                .occurredAt(event.getOccurredAt())
                .build();
        auditLock.lock();
        try {
            if (auditEvents.size() >= MAX_AUDIT_EVENTS) {
                auditEvents.removeFirst();
            }
            auditEvents.addLast(record);
        } finally {
            if (auditLock.isHeldByCurrentThread()) {
                auditLock.unlock();
            }
        }
    }

    /**
     * 获取当前已采集的 MFA 审计轨迹快照（按时间倒序）
     *
     * @return 不可变审计视图列表
     */
    public List<MfaAuditEventVO> listAuditEvents() {
        auditLock.lock();
        try {
            List<MfaAuditEventVO> list = new ArrayList<>(auditEvents.size());
            auditEvents.descendingIterator().forEachRemaining(list::add);
            return List.copyOf(list);
        } finally {
            if (auditLock.isHeldByCurrentThread()) {
                auditLock.unlock();
            }
        }
    }

    /**
     * 重置全部演示账户恢复码池与审计日志（供测试隔离清理）
     */
    public void resetAll() {
        recoveryLock.lock();
        try {
            accountRecoveryHashes.clear();
        } finally {
            if (recoveryLock.isHeldByCurrentThread()) {
                recoveryLock.unlock();
            }
        }
        auditLock.lock();
        try {
            auditEvents.clear();
        } finally {
            if (auditLock.isHeldByCurrentThread()) {
                auditLock.unlock();
            }
        }
    }
}
