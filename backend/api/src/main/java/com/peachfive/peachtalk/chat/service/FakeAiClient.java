package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Blocked;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// FastAPI 없이 개발·테스트할 때 쓰는 가짜 답변. peachtalk.ai.client=fake 이거나 값이 없으면 등록된다
// 메시지에 아래 표시를 넣으면 차단 응답을 흉내 낸다
// 감정은 FastAPI처럼 기본 neutral을 주고, 메시지에 [감정:happy]처럼 넣으면 그 값을 그대로 준다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.client", havingValue = "fake", matchIfMissing = true)
public class FakeAiClient implements AiClient {

    private static final String BLOCK_INPUT_MARK = "[입력차단]";
    private static final String BLOCK_OUTPUT_MARK = "[출력차단]";
    private static final Pattern EMOTION_MARK = Pattern.compile("\\[감정:([^\\]]*)]");

    @Override
    public AiChatResponse chat(AiChatRequest request) {
        String text = request.message().text();
        if (text.contains(BLOCK_INPUT_MARK)) {
            return blocked("INPUT");
        }
        if (text.contains(BLOCK_OUTPUT_MARK)) {
            return blocked("OUTPUT");
        }
        String answer = "[가짜 답변] " + request.persona().name() + "이(가) 받은 메시지: " + text;
        return new AiChatResponse(AiChatResponse.ANSWER, new Answer(answer, emotionOf(text)), null);
    }

    private String emotionOf(String text) {
        Matcher matcher = EMOTION_MARK.matcher(text);
        return matcher.find() ? matcher.group(1) : "neutral";
    }

    private AiChatResponse blocked(String stage) {
        return new AiChatResponse(AiChatResponse.BLOCKED, null, new Blocked(stage, "FAKE_BLOCK", "가짜 차단"));
    }
}
