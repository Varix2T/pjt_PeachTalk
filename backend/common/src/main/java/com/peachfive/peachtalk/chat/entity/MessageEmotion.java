package com.peachfive.peachtalk.chat.entity;

import java.util.Arrays;
import java.util.Locale;

/**
 * AI 답변의 캐릭터 표정. 앱 시네마 화면이 표정 이미지를 고를 때 쓴다.
 * 사용자의 감정이 아니라 캐릭터가 그 대사를 할 때의 표정이다. 모든 캐릭터가 같은 다섯 가지를 쓴다.
 * 값 정의: ai-service/docs/chat-emotion-handoff.md (S15P31C109-151)
 */
public enum MessageEmotion {
    NEUTRAL,
    HAPPY,
    SHY,
    WORRIED,
    SURPRISED;

    // FastAPI가 준 문자열("happy")을 바꾼다. 없거나 모르는 값이면 null (전송은 실패시키지 않는다)
    public static MessageEmotion from(String value) {
        if (value == null) {
            return null;
        }
        return Arrays.stream(values())
                .filter(emotion -> emotion.name().equalsIgnoreCase(value.strip()))
                .findFirst()
                .orElse(null);
    }

    // 앱에 줄 값. 소문자 ("happy")
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
