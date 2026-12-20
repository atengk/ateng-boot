package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.mfa.model.RecoveryCodeBatch;
import io.github.atengk.boot.mfa.model.RecoveryCodeMatchResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RecoveryCodeEngine} 高熵生成、无歧义字符表与无早退核销测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class RecoveryCodeEngineTest {

    @Test
    void shouldGenerateUniqueUnambiguousCodesAndMaskToString() {
        RecoveryCodeBatch batch = RecoveryCodeEngine.generateBatch(8, 10, 5, "-", 10_000);
        assertThat(batch.plainCodes()).hasSize(8);
        assertThat(batch.hashedCodes()).hasSize(8);

        Set<String> seen = new HashSet<>(batch.plainCodes());
        assertThat(seen).hasSize(8);

        for (String code : batch.plainCodes()) {
            assertThat(code).matches("^[23456789ABCDEFGHJKMNPQRSTVWXYZ]{5}-[23456789ABCDEFGHJKMNPQRSTVWXYZ]{5}$");
            assertThat(code).doesNotContain("0", "O", "1", "I", "L", "U");
            assertThat(batch.toString()).doesNotContain(code);
        }
        for (String hash : batch.hashedCodes()) {
            assertThat(hash).startsWith("$pbkdf2-sha256$10000$");
            assertThat(batch.toString()).doesNotContain(hash);
        }
    }

    @Test
    void shouldProduceDifferentSaltedHashesAndVerifyNormalizedInputs() {
        String code = "AB234-CD567";
        String hash1 = RecoveryCodeEngine.hash(code, 10_000, "-");
        String hash2 = RecoveryCodeEngine.hash(code, 10_000, "-");
        assertThat(hash1).isNotEqualTo(hash2);

        assertThat(RecoveryCodeEngine.verify("ab234 cd567", hash1, "-")).isTrue();
        assertThat(RecoveryCodeEngine.verify("  ab234cd567  ", hash1, "-")).isTrue();
        assertThat(RecoveryCodeEngine.verify("WRONG-CODE1", hash1, "-")).isFalse();
        assertThat(RecoveryCodeEngine.verify("   ", hash1, "-")).isFalse();
        assertThat(RecoveryCodeEngine.verify(code, "not-a-valid-hash", "-")).isFalse();
    }

    @Test
    void shouldSupportFullScanMatchingAndSingleUseConsumptionFlow() {
        RecoveryCodeBatch batch = RecoveryCodeEngine.generateBatch(5, 10, 5, "-", 10_000);
        List<String> storedHashes = new ArrayList<>(batch.hashedCodes());

        String targetPlain = batch.plainCodes().get(3).toLowerCase().replace("-", " ");
        RecoveryCodeMatchResult firstMatch = RecoveryCodeEngine.match(targetPlain, storedHashes, "-");
        assertThat(firstMatch.matched()).isTrue();
        assertThat(firstMatch.matchedIndex()).isEqualTo(3);
        assertThat(firstMatch.matchedHash()).isEqualTo(storedHashes.get(3));

        storedHashes.remove(firstMatch.matchedIndex());

        RecoveryCodeMatchResult secondMatch = RecoveryCodeEngine.match(targetPlain, storedHashes, "-");
        assertThat(secondMatch.matched()).isFalse();
        assertThat(secondMatch.matchedIndex()).isEqualTo(-1);
        assertThat(secondMatch.matchedHash()).isNull();
    }

    @Test
    void shouldSupportUngroupedAndCustomSeparatorFormats() {
        List<String> ungrouped = RecoveryCodeEngine.generatePlainCodes(3, 12, 0, "-");
        for (String code : ungrouped) {
            assertThat(code).hasSize(12);
            assertThat(code).doesNotContain("-");
        }

        RecoveryCodeBatch underscoreBatch = RecoveryCodeEngine.generateBatch(2, 12, 4, "_", 10_000);
        String plain = underscoreBatch.plainCodes().get(0);
        assertThat(plain.split("_")).hasSize(3);
        assertThat(RecoveryCodeEngine.verify(plain.toLowerCase(), underscoreBatch.hashedCodes().get(0), "_"))
                .isTrue();
    }
}
