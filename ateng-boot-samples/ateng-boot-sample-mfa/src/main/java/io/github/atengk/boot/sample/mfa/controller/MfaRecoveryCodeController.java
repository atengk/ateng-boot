package io.github.atengk.boot.sample.mfa.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.mfa.model.RecoveryCodeBatch;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import io.github.atengk.boot.sample.mfa.dto.RecoveryConsumeRequest;
import io.github.atengk.boot.sample.mfa.dto.RecoveryGenerateRequest;
import io.github.atengk.boot.sample.mfa.dto.RecoveryVerifySingleRequest;
import io.github.atengk.boot.sample.mfa.service.AccountMfaDemoService;
import io.github.atengk.boot.sample.mfa.vo.RecoveryBatchVO;
import io.github.atengk.boot.sample.mfa.vo.RecoveryConsumeVO;
import io.github.atengk.boot.sample.mfa.vo.RecoverySingleVerifyVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 领域二：一次性紧急恢复码签发、单条核验与账户全量扫描消费控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/mfa/recovery")
@RequiredArgsConstructor
public class MfaRecoveryCodeController {

    private final MfaTemplate mfaTemplate;
    private final MfaProperties mfaProperties;
    private final AccountMfaDemoService accountMfaDemoService;

    /**
     * 生成一批一次性高熵恢复码及其加盐 PBKDF2 慢哈希（若传入 subjectKey 则同步写入演示账号池）
     *
     * @param request 生成参数请求（允许为空，回退全局默认配置）
     * @return 明文与哈希成对载体视图
     */
    @PostMapping("/generate")
    public Result<RecoveryBatchVO> generate(@Valid @RequestBody(required = false) RecoveryGenerateRequest request) {
        RecoveryGenerateRequest req = request != null ? request : new RecoveryGenerateRequest();
        MfaProperties.RecoveryProperties defaults = mfaProperties.getRecovery();

        RecoveryCodeBatch batch;
        if (req.getCodeLength() != null || req.getGroupSize() != null || req.getSeparator() != null) {
            int count = req.getCount() != null ? req.getCount() : defaults.getCount();
            int length = req.getCodeLength() != null ? req.getCodeLength() : defaults.getCodeLength();
            int groupSize = req.getGroupSize() != null ? req.getGroupSize() : defaults.getGroupSize();
            String sep = req.getSeparator() != null ? req.getSeparator() : defaults.getSeparator();
            batch = mfaTemplate.generateRecoveryCodes(count, length, groupSize, sep);
        } else if (req.getCount() != null) {
            batch = mfaTemplate.generateRecoveryCodes(req.getCount());
        } else {
            batch = mfaTemplate.generateRecoveryCodes();
        }

        if (req.getSubjectKey() != null && !req.getSubjectKey().isBlank()) {
            accountMfaDemoService.saveRecoveryHashes(req.getSubjectKey(), batch.hashedCodes());
        }

        return Result.success(RecoveryBatchVO.builder()
                .count(batch.plainCodes().size())
                .plainCodes(batch.plainCodes())
                .hashedCodes(batch.hashedCodes())
                .build());
    }

    /**
     * 核验单条恢复码与持久化哈希是否匹配，并检测是否需要平滑重哈希升级
     *
     * @param request 单条核验请求
     * @return 匹配与升级标记视图
     */
    @PostMapping("/verify-single")
    public Result<RecoverySingleVerifyVO> verifySingle(@Valid @RequestBody RecoveryVerifySingleRequest request) {
        boolean matched = mfaTemplate.verifyRecoveryCode(request.getRawCode(), request.getHashedCode());
        boolean needsRehash = matched && mfaTemplate.needsRecoveryCodeRehash(request.getHashedCode());
        return Result.success(RecoverySingleVerifyVO.builder()
                .matched(matched)
                .needsRehash(needsRehash)
                .build());
    }

    /**
     * 对已绑定演示账号执行无早退全量扫描并原子消费移除已使用的恢复码
     *
     * @param request 核销请求
     * @return 核销结果与剩余可用恢复码数量视图
     */
    @PostMapping("/consume")
    public Result<RecoveryConsumeVO> consume(@Valid @RequestBody RecoveryConsumeRequest request) {
        return Result.success(accountMfaDemoService.consumeRecoveryCode(request.getSubjectKey(), request.getRawCode()));
    }
}
