package com.peachfive.peachtalk.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

// 회원가입 요청의 request 파트 (Notion AUTH-1, multipart/form-data)
// 길이 제한은 DB 컬럼·제약(V1__create_member_tables.sql)과 맞춘다
public record SignupRequest(
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식이 올바르지 않습니다.")
        @Size(max = 100, message = "이메일은 100자 이하로 입력해 주세요.")
        String email,

        // 8자 이상, 영문·숫자 포함, 공백 불가 (S15P31C109-91 비밀번호 정책). BCrypt 입력 한도 때문에 64자까지
        @NotBlank(message = "비밀번호를 입력해 주세요.")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d)\\S{8,64}$",
                message = "비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.")
        String password,

        @NotBlank(message = "닉네임을 입력해 주세요.")
        @Size(min = 2, max = 12, message = "닉네임은 2~12자로 입력해 주세요.")
        String nickname,

        @NotNull(message = "생일을 입력해 주세요.")
        @Past(message = "생일은 오늘 이전 날짜로 입력해 주세요.")
        LocalDate birthday,

        @Size(max = 60, message = "상태 메시지는 60자 이하로 입력해 주세요.")
        String statusMessage,

        @NotNull(message = "필수 약관에 모두 동의해 주세요.")
        List<@Valid AgreementRequest> agreements) {
}
