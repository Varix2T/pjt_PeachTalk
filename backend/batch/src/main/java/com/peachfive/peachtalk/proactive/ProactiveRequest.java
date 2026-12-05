package com.peachfive.peachtalk.proactive;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.AiMessage;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.Persona;
import java.util.List;

/**
 * FastAPI POST /proactive 요청 본문 (S15P31C109-279·321, Notion 명세 chat | AI 대화 /proactive).
 * /chat과 같은 history·persona에 현재 사용자 메시지가 없고 trigger 힌트가 붙는다.
 */
public record ProactiveRequest(
        Long userId,
        Long characterId,
        List<AiMessage> history,
        Persona persona,
        Trigger trigger
) {
    // 왜 말을 거는지. 값이 없는 칸(null)은 JSON에 넣지 않는다
    //   IDLE(마지막 대화 뒤 경과):  { type, idleHours }
    //   SCHEDULE(일정 기반, 321):  { type, eventId, versionId }  ← FastAPI가 versionId로 일정이 아직 유효한지 확인한다
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Trigger(String type, Long idleHours, Long eventId, Long versionId) {
        public static final String IDLE = "IDLE";
        public static final String SCHEDULE = "SCHEDULE";

        public static Trigger idle(long idleHours) {
            return new Trigger(IDLE, idleHours, null, null);
        }

        public static Trigger schedule(long eventId, long versionId) {
            return new Trigger(SCHEDULE, null, eventId, versionId);
        }
    }
}
