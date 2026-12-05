package com.peachfive.peachtalk.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 메시지 전송 요청. 500자 제한은 앱 입력창(ChatInput maxLength)과 같다
public record SendMessageRequest(
        @NotBlank(message = "메시지를 입력해 주세요.")
        @Size(max = 500, message = "메시지는 500자 이하로 입력해 주세요.")
        String text,

        @NotBlank(message = "메시지 ID가 필요합니다.")
        @Size(max = 100, message = "메시지 ID는 100자 이하여야 합니다.")
        String clientMessageId
) {
}
