package com.peachfive.peachtalk.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

// 관리자 캐릭터 이벤트 메시지 등록 요청 (POST /api/admin/characters/{id}/events, application/json. S15P31C109-418)
// 길이 제한은 DB 컬럼(V24)과 맞춘다
// - 필수: title(관리용, 앱에 안 보임)·body({닉네임}은 보낼 때 회원 닉네임으로 바뀐다)·sendAt(시간대 포함 ISO 8601)
// - 선택: linkUrl·linkLabel. 둘 다 보내거나 둘 다 비운다(빈 문자열 = 없음). 주소는 https://만
// 링크 짝·https·"보낼 시각은 지금 이후"·숨긴 캐릭터는 AdminCharacterEventService가 확인한다
public record AdminCharacterEventCreateRequest(
        @NotBlank(message = "제목을 입력해 주세요.")
        @Size(max = 100, message = "제목은 100자 이하로 입력해 주세요.")
        String title,

        @NotBlank(message = "보낼 내용을 입력해 주세요.")
        @Size(max = 1000, message = "보낼 내용은 1000자 이하로 입력해 주세요.")
        String body,

        @Size(max = 500, message = "링크 주소는 500자 이하로 입력해 주세요.")
        String linkUrl,

        @Size(max = 20, message = "버튼 문구는 20자 이하로 입력해 주세요.")
        String linkLabel,

        @NotNull(message = "보낼 시각을 입력해 주세요.")
        OffsetDateTime sendAt) {
}
