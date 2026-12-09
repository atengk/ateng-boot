package io.github.atengk.boot.core.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RFC 4648 Base32Util 编解码与对抗性边界单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("Base32Util RFC 4648 编解码测试")
class Base32UtilTest {

    @ParameterizedTest(name = "RFC 4648 §10 测试向量: plain=''{0}'' -> encoded=''{1}''")
    @CsvSource({
            "'', ''",
            "f, MY======",
            "fo, MZXQ====",
            "foo, MZXW6===",
            "foob, MZXW6YQ=",
            "fooba, MZXW6YTB",
            "foobar, MZXW6YTBOI======"
    })
    void shouldMatchRfc4648StandardVectors(String plain, String expectedBase32) {
        byte[] raw = plain.getBytes(StandardCharsets.US_ASCII);
        String encoded = Base32Util.encode(raw);
        assertThat(encoded).isEqualTo(expectedBase32);
        assertThat(Base32Util.encodeUtf8(plain)).isEqualTo(expectedBase32);
        assertThat(Base32Util.decode(encoded)).isEqualTo(raw);
        assertThat(Base32Util.decodeToUtf8(encoded)).isEqualTo(plain);
        assertThat(Base32Util.isValid(encoded)).isTrue();
    }

    @ParameterizedTest(name = "RFC 4648 无填充模式测试向量: plain=''{0}'' -> unpadded=''{1}''")
    @CsvSource({
            "'', ''",
            "f, MY",
            "fo, MZXQ",
            "foo, MZXW6",
            "foob, MZXW6YQ",
            "fooba, MZXW6YTB",
            "foobar, MZXW6YTBOI"
    })
    void shouldSupportWithoutPaddingRoundTrip(String plain, String expectedUnpadded) {
        byte[] raw = plain.getBytes(StandardCharsets.US_ASCII);
        String encoded = Base32Util.encodeWithoutPadding(raw);
        assertThat(encoded).isEqualTo(expectedUnpadded);
        assertThat(Base32Util.encodeUtf8WithoutPadding(plain)).isEqualTo(expectedUnpadded);
        assertThat(Base32Util.decode(encoded)).isEqualTo(raw);
        assertThat(Base32Util.decodeToUtf8(encoded)).isEqualTo(plain);
        assertThat(Base32Util.isValid(encoded)).isTrue();
    }

    @Test
    @DisplayName("RFC 6238 TOTP 标准 20 字节密钥编解码往返与全部余数长度校验")
    void shouldHandleTotpSecretAndAllByteLengths() {
        byte[] totpSecret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertThat(Base32Util.encode(totpSecret)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(Base32Util.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")).isEqualTo(totpSecret);

        // 全 256 字节值与 1..15 字节全长度往返
        byte[] allBytes = new byte[256];
        for (int i = 0; i < 256; i++) {
            allBytes[i] = (byte) i;
        }
        String allEncoded = Base32Util.encode(allBytes);
        assertThat(Base32Util.decode(allEncoded)).isEqualTo(allBytes);
        assertThat(Base32Util.decode(Base32Util.encodeWithoutPadding(allBytes))).isEqualTo(allBytes);

        for (int len = 1; len <= 15; len++) {
            byte[] slice = new byte[len];
            System.arraycopy(allBytes, len * 7, slice, 0, len);
            String padded = Base32Util.encode(slice, true);
            String unpadded = Base32Util.encode(slice, false);
            assertThat(padded.length() % 8).isZero();
            assertThat(unpadded).doesNotContain("=");
            assertThat(Base32Util.decode(padded)).isEqualTo(slice);
            assertThat(Base32Util.decode(unpadded)).isEqualTo(slice);
        }
    }

    @Test
    @DisplayName("大小写不敏感、空白与连字符容错及严格模式控制")
    void shouldHandleWhitespaceHyphenAndStrictMode() {
        // 小写与混合连字符/空白容错解码
        assertThat(new String(Base32Util.decode("  jbsw-y3dp\nee======  "), StandardCharsets.UTF_8))
                .isEqualTo("Hello!");
        byte[] binaryDecoded = Base32Util.decode("  jbsw-y3dp\nehpk 3pxp  ");
        assertThat(binaryDecoded).containsExactly(
                'H', 'e', 'l', 'l', 'o', '!',
                (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF
        );

        String lowerPadded = "mzxw6ytboi======";
        assertThat(Base32Util.decodeToUtf8(lowerPadded)).isEqualTo("foobar");

        // 关闭容错开关后拒绝空白与连字符
        assertThat(Base32Util.isValid("JBSW-Y3DP", true)).isTrue();
        assertThat(Base32Util.isValid("JBSW-Y3DP", false)).isFalse();
        assertThat(Base32Util.isValid("JBSW Y3DP", false)).isFalse();
        assertThatThrownBy(() -> Base32Util.decode("JBSW-Y3DP", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Base32Util.decode("JBSW Y3DP", false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("null 与空输入边界行为")
    void shouldHandleNullAndEmptySafely() {
        assertThat(Base32Util.encode(null)).isNull();
        assertThat(Base32Util.encodeWithoutPadding(null)).isNull();
        assertThat(Base32Util.encode(null, true)).isNull();
        assertThat(Base32Util.encodeUtf8(null)).isNull();
        assertThat(Base32Util.encodeUtf8WithoutPadding(null)).isNull();
        assertThat(Base32Util.decode(null)).isNull();
        assertThat(Base32Util.decode(null, false)).isNull();
        assertThat(Base32Util.decodeToUtf8(null)).isNull();
        assertThat(Base32Util.isValid(null)).isFalse();

        assertThat(Base32Util.encode(new byte[0])).isEmpty();
        assertThat(Base32Util.encodeWithoutPadding(new byte[0])).isEmpty();
        assertThat(Base32Util.decode("")).isEmpty();
        assertThat(Base32Util.decode("   ---  ")).isEmpty();
        assertThat(Base32Util.isValid("")).isTrue();
    }

    @ParameterizedTest(name = "拒绝非法字符、错误长度、错误填充与非零尾位: ''{0}''")
    @ValueSource(strings = {
            "0",
            "1",
            "8",
            "9",
            "MY!=====",
            "MZXW6/==",
            "中文",
            "A",
            "ABC",
            "ABCDEF",
            "========",
            "MY==",
            "MZXQ===",
            "MZXW6YTB=",
            "MY=A====",
            "MZ",
            "MZXR",
            "MZXW7",
            "MZXW6YR"
    })
    void shouldRejectInvalidBase32Inputs(String invalidInput) {
        assertThat(Base32Util.isValid(invalidInput)).isFalse();
        assertThatThrownBy(() -> Base32Util.decode(invalidInput))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
