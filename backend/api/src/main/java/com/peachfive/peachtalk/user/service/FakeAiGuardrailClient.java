package com.peachfive.peachtalk.user.service;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// [가짜 구현] FastAPI 없이 개발·테스트할 때 쓰는 입력 검사
// 문장에 [차단]이 들어 있으면 차단, 아니면 통과로 흉내 낸다 (채팅용 FakeAiClient의 [입력차단]과 같은 방식)
//
// peachtalk.ai.guardrail-client=fake 이거나 값이 없으면 등록된다
// 채팅용 peachtalk.ai.client와 설정을 따로 둔다: 채팅만 fastapi로 바꿔도 이 가짜는 계속 쓰인다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.guardrail-client", havingValue = "fake", matchIfMissing = true)
public class FakeAiGuardrailClient implements AiGuardrailClient {

    public static final String BLOCK_MARK = "[차단]";

    // 테스트에서 "검사를 불렀는지"를 확인하는 기록 (가입·닉네임 변경 한 건당 하나라 크게 늘지 않는다)
    // 테스트가 @MockitoBean으로 새 Spring 컨텍스트를 만들지 않고 기존 컨텍스트를 같이 쓰게 하려고 둔다
    private final List<String> checkedTexts = new CopyOnWriteArrayList<>();

    @Override
    public boolean isBlocked(String text) {
        checkedTexts.add(text);
        return text != null && text.contains(BLOCK_MARK);
    }

    // 테스트용: 이 문장을 검사한 적이 있는지
    public boolean wasChecked(String text) {
        return checkedTexts.contains(text);
    }
}
