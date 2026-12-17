package vip.mate.identityclient.mdm;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MdmFieldNormalizerTest {

    @Test
    void orgStatusAcceptsConfirmedCodesCaseInsensitively() {
        assertThat(MdmFieldNormalizer.orgActive("QYZT-QY")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("qyzt-qy")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive(" QYZT-QY ")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("QYZT-TY")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("qyzt-ty")).isFalse();
    }

    @Test
    void orgStatusAcceptsLegacyLenientValues() {
        assertThat(MdmFieldNormalizer.orgActive("启用")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("1")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("qy")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("active")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("enabled")).isTrue();
        assertThat(MdmFieldNormalizer.orgActive("停用")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("0")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("zt")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("2")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("disabled")).isFalse();
        assertThat(MdmFieldNormalizer.orgActive("inactive")).isFalse();
    }

    @Test
    void orgStatusRejectsUnknownValues() {
        assertThatThrownBy(() -> MdmFieldNormalizer.orgActive("启用中"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sys_status");
        assertThatThrownBy(() -> MdmFieldNormalizer.orgActive(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void personDeleteAcceptsConfirmedAndChineseCodes() {
        assertThat(MdmFieldNormalizer.personDeleted("00901")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("是")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("Y")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("true")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("yes")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("deleted")).isTrue();
        assertThat(MdmFieldNormalizer.personDeleted("00900")).isFalse();
        assertThat(MdmFieldNormalizer.personDeleted("否")).isFalse();
        assertThat(MdmFieldNormalizer.personDeleted("N")).isFalse();
        assertThat(MdmFieldNormalizer.personDeleted("false")).isFalse();
        assertThat(MdmFieldNormalizer.personDeleted("no")).isFalse();
    }

    @Test
    void personDeleteRejectsUnknownValues() {
        assertThatThrownBy(() -> MdmFieldNormalizer.personDeleted("maybe"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sys_delete");
        assertThatThrownBy(() -> MdmFieldNormalizer.personDeleted(""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void personEmployedAcceptsConfirmedOaCodes() {
        for (String code : MdmFieldNormalizer.PERSON_EMP_ACTIVE) {
            assertThat(MdmFieldNormalizer.personEmployed(code)).isTrue();
        }
        for (String code : MdmFieldNormalizer.PERSON_EMP_INACTIVE) {
            assertThat(MdmFieldNormalizer.personEmployed(code)).isFalse();
        }
    }

    @Test
    void personEmployedRejectsUnknownValues() {
        assertThatThrownBy(() -> MdmFieldNormalizer.personEmployed("在职"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("emp_status");
        assertThatThrownBy(() -> MdmFieldNormalizer.personEmployed(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void versionAcceptsDigitsUpTo19Places() {
        assertThat(MdmFieldNormalizer.parseVersion("1")).isEqualTo(1L);
        assertThat(MdmFieldNormalizer.parseVersion("0")).isZero();
        assertThat(MdmFieldNormalizer.parseVersion("1793935972000")).isEqualTo(1793935972000L);
        assertThat(MdmFieldNormalizer.parseVersion("9223372036854775807"))
                .isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void versionRejectsLongerOrMalformedValues() {
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion("1.0"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion("-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion("abc"))
                .isInstanceOf(IllegalArgumentException.class);
        // 20 位数字：超出统一契约（long 可表示范围）
        assertThatThrownBy(() -> MdmFieldNormalizer.parseVersion("12345678901234567890"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VERSION");
    }
}
