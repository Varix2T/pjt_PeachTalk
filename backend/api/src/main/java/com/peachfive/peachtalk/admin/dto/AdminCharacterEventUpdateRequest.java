package com.peachfive.peachtalk.admin.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

// 관리자 캐릭터 이벤트 메시지 수정 요청 (PATCH /api/admin/events/{id}, application/json. S15P31C109-418)
// 보낸 값만 바꾼다 (null = 그대로). 보낼 예정(SCHEDULED)인 이벤트만 고칠 수 있다
// - title·body는 보낼 거면 내용이 있어야 한다 (빈 문자열·공백만 있으면 400)
// - linkUrl·linkLabel은 빈 문자열을 보내면 지운다. 고친 뒤에도 둘 다 있거나 둘 다 없어야 한다
// - sendAt은 보낼 거면 지금 이후여야 한다
public record AdminCharacterEventUpdateRequest(
        @Size(max = 100, message = "제목은 100자 이하로 입력해 주세요.")
        @Pattern(regexp = HAS_TEXT, message = "제목을 입력해 주세요.")
        String title,

        @Size(max = 1000, message = "보낼 내용은 1000자 이하로 입력해 주세요.")
        @Pattern(regexp = HAS_TEXT, message = "보낼 내용을 입력해 주세요.")
        String body,

        @Size(max = 500, message = "링크 주소는 500자 이하로 입력해 주세요.")
        String linkUrl,

        @Size(max = 20, message = "버튼 문구는 20자 이하로 입력해 주세요.")
        String linkLabel,

        OffsetDateTime sendAt) {

    // 공백이 아닌 글자가 하나라도 있어야 한다 (AdminCharacterUpdateRequest와 같은 방식. @Pattern은 null이면 검사하지 않는다)
    private static final String HAS_TEXT = "(?s).*\\S.*";
}
