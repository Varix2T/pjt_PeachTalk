package com.peachfive.peachtalk.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 비밀번호 재설정 (Notion AUTH-9, S15P31C109-112)
// 이메일·새 비밀번호 검사는 가입(SignupRequest)과 같다
// 형식 오류는 코드를 확인하기 전에 400으로 끝나므로 코드가 소모되지 않는다 (비밀번호만 고쳐 다시 보내면 된다)
public record PasswordResetConfirmRequest(
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식이 올바르지 않습니다.")
        @Size(max = 100, message = "이메일은 100자 이하로 입력해 주세요.")
        String email,

        // AUTH-8로 메일에서 받은 숫자 6자리. 0으로 시작할 수 있어 문자열로 받는다
        @NotBlank(message = "인증 코드를 입력해 주세요.")
        @Pattern(regexp = "^\\d{6}$", message = "인증 코드는 숫자 6자리로 입력해 주세요.")
        String code,

        // 가입과 같은 정책: 8자 이상, 영문·숫자 포함, 공백 불가, 64자까지 (S15P31C109-91)
        @NotBlank(message = "비밀번호를 입력해 주세요.")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d)\\S{8,64}$",
                message = "비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.")
        String newPassword) {
}
