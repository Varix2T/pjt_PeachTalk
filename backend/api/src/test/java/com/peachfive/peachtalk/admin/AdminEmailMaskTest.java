package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.admin.dto.AdminEmailMask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

// 관리자 응답의 이메일 가림 규칙 (S15P31C109-366)
class AdminEmailMaskTest {

    @ParameterizedTest
    @CsvSource({
            "ssafy@ssafy.com, s****y@s****y.com",
            // 길이가 달라도 별표는 4개
            "abc@naver.com, a****c@n****r.com",
            "verylongname@example.com, v****e@e****e.com",
            // 첫 번째 점 뒤는 그대로
            "fan@yahoo.co.kr, f****n@y****o.co.kr",
            // 짧은 @ 앞부분: 원본이 드러나지 않는다
            "ab@ssafy.com, a****@s****y.com",
            "a@ssafy.com, ****@s****y.com",
            // 짧은 도메인 이름
            "ssafy@ab.com, s****y@a****.com",
            "ssafy@a.com, s****y@****.com",
            // 점이 없는 도메인
            "ssafy@localhost, s****y@l****t",
    })
    void mask_keepsOnlyFirstAndLastCharacter(String email, String expected) {
        assertThat(AdminEmailMask.mask(email)).isEqualTo(expected);
    }

    @Test
    void mask_null_returnsNull() {
        assertThat(AdminEmailMask.mask(null)).isNull();
    }

    @Test
    void mask_withoutAtSign_masksWholeValue() {
        assertThat(AdminEmailMask.mask("notanemail")).isEqualTo("n****l");
    }
}
