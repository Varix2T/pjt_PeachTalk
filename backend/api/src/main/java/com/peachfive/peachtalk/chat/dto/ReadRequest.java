package com.peachfive.peachtalk.chat.dto;

import jakarta.validation.constraints.NotNull;

// 읽음 처리 요청. 앱이 화면에 보여 준 가장 최신 메시지의 ID (응답의 id 문자열을 그대로 보내도 된다)
public record ReadRequest(
        @NotNull(message = "읽은 메시지 ID가 필요합니다.")
        Long lastReadMessageId
) {
}
