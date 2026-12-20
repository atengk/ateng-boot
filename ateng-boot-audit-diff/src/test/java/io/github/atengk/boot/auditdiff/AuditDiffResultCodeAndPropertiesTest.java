package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AuditDiffResultCode}、{@link AuditDiffException} 与 {@link AuditDiffProperties} 契约测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AuditDiffResultCodeAndPropertiesTest {

    @Test
    void shouldAssignUniqueCodesWithinReservedSegment66001To66999() {
        Set<Integer> seenCodes = new HashSet<>();
        for (AuditDiffResultCode resultCode : AuditDiffResultCode.values()) {
            assertThat(resultCode.getCode()).isBetween(66001, 66999);
            assertThat(resultCode.getMsg()).isNotBlank();
            assertThat(seenCodes.add(resultCode.getCode())).isTrue();
        }
    }

    @Test
    void shouldPreserveCauseChainInAuditDiffException() {
        IllegalStateException rootCause = new IllegalStateException("underlying reflection failure");
        AuditDiffException exception = new AuditDiffException(
                AuditDiffResultCode.DIFF_COMPUTE_FAILED,
                "对象比对异常",
                rootCause
        );
        assertThat(exception.getResultCode()).isEqualTo(AuditDiffResultCode.DIFF_COMPUTE_FAILED);
        assertThat(exception.getCode()).isEqualTo(66005);
        assertThat(exception.getMsg()).isEqualTo("对象比对异常");
        assertThat(exception.getCause()).isSameAs(rootCause);
    }

    @Test
    void shouldValidateDefaultAndInvalidAuditDiffProperties() {
        AuditDiffProperties properties = new AuditDiffProperties();
        properties.validate();

        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.getDefaultScanMode()).isEqualTo(DiffScanMode.ALL_FIELDS);
        assertThat(properties.getMaxDepth()).isEqualTo(5);
        assertThat(properties.getMaxValueLength()).isEqualTo(2048);
        assertThat(properties.getMaxDiffItems()).isEqualTo(200);
        assertThat(properties.getMaxSummaryLength()).isEqualTo(500);
        assertThat(properties.effectiveIgnoredFields())
                .contains("createTime", "updateTime", "createBy", "updateBy", "version", "deleted");

        AuditDiffProperties invalidMode = new AuditDiffProperties();
        invalidMode.setDefaultScanMode(DiffScanMode.DEFAULT);
        assertThatThrownBy(invalidMode::validate)
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.CONFIG_INVALID);

        AuditDiffProperties invalidDepth = new AuditDiffProperties();
        invalidDepth.setMaxDepth(0);
        assertThatThrownBy(invalidDepth::validate)
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.CONFIG_INVALID);

        AuditDiffProperties invalidZone = new AuditDiffProperties();
        invalidZone.setTimeZone("Invalid/Zone_XYZ");
        assertThatThrownBy(invalidZone::validate)
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.CONFIG_INVALID);

        AuditDiffProperties invalidPattern = new AuditDiffProperties();
        invalidPattern.setDateTimePattern("invalid-pattern-V");
        assertThatThrownBy(invalidPattern::validate)
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.CONFIG_INVALID);
    }

    @Test
    void shouldValidateCoreIBaseEnumContracts() {
        assertEnumContract(DiffChangeType.class, DiffChangeType.values());
        assertEnumContract(DiffScanMode.class, DiffScanMode.values());
        assertEnumContract(DiffProtectionMode.class, DiffProtectionMode.values());
    }

    private <E extends Enum<E> & IBaseEnum<String>> void assertEnumContract(Class<E> enumClass, E[] constants) {
        Set<String> codes = new HashSet<>();
        for (E constant : constants) {
            assertThat(constant.getCode()).isNotBlank();
            assertThat(constant.getLabel()).isNotBlank();
            assertThat(codes.add(constant.getCode())).isTrue();
            assertThat(EnumUtil.fromCode(enumClass, constant.getCode())).contains(constant);
        }
    }
}
