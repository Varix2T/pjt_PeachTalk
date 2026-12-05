package com.peachfive.peachtalk.chat.dto;

import java.util.List;

// 검색 결과 주변 대화 (앱 API_CONTRACT.md 3.3). items는 고른 메시지와 앞뒤 메시지를 오래된 순으로.
// previousCursor: 더 오래된 메시지가 남아 있으면 이력 조회의 cursor로 넘길 값 (없으면 null)
// nextCursor: 더 최신 메시지가 남아 있으면 이력 조회의 after로 넘길 값 (없으면 null)
public record ChatContextResponse(
        List<ChatMessageResponse> items,
        String previousCursor,
        String nextCursor
) {
}
