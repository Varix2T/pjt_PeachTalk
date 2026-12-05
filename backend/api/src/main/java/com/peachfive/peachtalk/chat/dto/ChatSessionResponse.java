package com.peachfive.peachtalk.chat.dto;

import java.time.OffsetDateTime;

// 대화 목록의 대화방 한 개 (앱 ChatSession 타입).
// lastMessage는 차단되지 않은 가장 최근 메시지, updatedAt은 그 메시지 시각 (메시지가 없으면 대화방 생성 시각)
// 캐릭터 표시 정보 (S15P31C109-404): 숨긴 캐릭터는 캐릭터 목록(GET /characters)에서 빠지므로
// 대화 목록·대화방이 이름·사진을 그려야 해서 여기 함께 담는다
//   characterName: 캐릭터 이름
//   characterProfileImageUrl: 대표 사진 주소(= 갤러리 1순위, 캐릭터 목록의 profileImageUrl과 같은 규칙). 없으면 null
//   characterHidden: 관리자가 숨긴 캐릭터면 true. 앱은 이 대화방을 읽기 전용으로 보여 준다
public record ChatSessionResponse(
        String characterId,
        String characterName,
        String characterProfileImageUrl,
        boolean characterHidden,
        ChatMessageResponse lastMessage,
        long unreadCount,
        OffsetDateTime updatedAt
) {
}
