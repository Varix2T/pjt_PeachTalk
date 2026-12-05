package com.peachfive.peachtalk.chat.dto;

import java.util.List;

// 대화 이력·검색 결과 한 페이지 (앱 API_CONTRACT.md 3.3). items는 이력이면 오래된 순, 검색이면 최신순.
// nextCursor는 더 오래된 메시지가 남아 있을 때 다음 요청의 cursor로 넘길 값 (없으면 null)
public record MessagePageResponse(
        List<ChatMessageResponse> items,
        String nextCursor
) {
}
