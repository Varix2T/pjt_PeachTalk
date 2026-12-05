package com.peachfive.peachtalk.user.dto;

import com.peachfive.peachtalk.user.entity.TermsType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

// 회원가입 요청의 약관 동의 한 건. 약관 본문은 앱이 보여 주고, 버전은 앱이 보낸 값을 그대로 저장한다
public record AgreementRequest(
        @NotNull(message = "약관 종류가 필요합니다.")
        TermsType termsType,

        @NotBlank(message = "약관 버전이 필요합니다.")
        @Size(max = 20, message = "약관 버전은 20자 이하여야 합니다.")
        String version,

        boolean agreed) {
}
