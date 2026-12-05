package com.peachfive.peachtalk.proactive;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// FastAPI 없이 발송 흐름을 확인할 때 쓰는 가짜 응답. peachtalk.ai.client=fake 이거나 값이 없으면 등록된다
// peachtalk.proactive.fake-result=SKIP 이면 SKIP 응답을 흉내 낸다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.client", havingValue = "fake", matchIfMissing = true)
public class FakeProactiveAiClient implements ProactiveAiClient {

    private final String fakeResult;

    public FakeProactiveAiClient(@Value("${peachtalk.proactive.fake-result:MESSAGE}") String fakeResult) {
        this.fakeResult = fakeResult;
    }

    @Override
    public ProactiveResponse generate(ProactiveRequest request) {
        if (ProactiveResponse.SKIP.equalsIgnoreCase(fakeResult)) {
            return new ProactiveResponse(ProactiveResponse.SKIP, null, "가짜 SKIP", null);
        }
        ProactiveRequest.Trigger trigger = request.trigger();
        String text = ProactiveRequest.Trigger.SCHEDULE.equals(trigger.type())
                ? "[가짜 선제발화] " + request.persona().name() + ": 오늘 일정 있다고 했지? 응원하려고 먼저 말 걸어 봤어. (일정 "
                        + trigger.eventId() + ", 버전 " + trigger.versionId() + ")"
                : "[가짜 선제발화] " + request.persona().name() + ": 잘 지내? "
                        + trigger.idleHours() + "시간 만에 생각나서 먼저 말 걸어 봤어.";
        return new ProactiveResponse(ProactiveResponse.MESSAGE,
                new ProactiveResponse.Message(text, "neutral"), null, null);
    }
}
