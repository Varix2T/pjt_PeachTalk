package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.user.dto.AiGuardrailRequest;
import com.peachfive.peachtalk.user.dto.AiGuardrailResponse;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

// 실제 FastAPI POST /guardrail/input 호출. peachtalk.ai.guardrail-client=fastapi 일 때 등록된다
// 응답: 통과 {"blocked":false} / 차단 {"blocked":true,"reason":...,"message":...}
// 판정을 받지 못하면(연결 실패·시간 초과·FastAPI 오류 상태·빈 응답) 통과로 처리하고 경고 로그만 남긴다
// FastAPI는 오류를 통과로 바꾸지 않으므로 이 정책은 메인 API 쪽 결정이다 (S15P31C109-303)
@Component
@ConditionalOnProperty(name = "peachtalk.ai.guardrail-client", havingValue = "fastapi")
public class FastApiGuardrailClient implements AiGuardrailClient {

    private static final Logger log = LoggerFactory.getLogger(FastApiGuardrailClient.class);

    private final RestClient restClient;

    public FastApiGuardrailClient(@Value("${peachtalk.ai.base-url}") String baseUrl,
                                  @Value("${peachtalk.ai.guardrail.connect-timeout}") Duration connectTimeout,
                                  @Value("${peachtalk.ai.guardrail.read-timeout}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout); // 가입·수정이 오래 멈추지 않게 채팅보다 짧게 기다린다
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public boolean isBlocked(String text) {
        try {
            AiGuardrailResponse response = restClient.post()
                    .uri("/guardrail/input")
                    .body(new AiGuardrailRequest(text))
                    .retrieve()   // 4xx·5xx면 예외를 던진다
                    .body(AiGuardrailResponse.class);
            if (response == null || response.blocked() == null) {
                log.warn("가드레일 응답에 판정이 없어 통과 처리");
                return false;
            }
            return response.blocked();
        } catch (RestClientException e) {
            // 검사한 문장은 로그에 남기지 않는다 (부적절한 표현·개인정보가 있을 수 있다)
            log.warn("가드레일 호출 실패로 통과 처리: {}", e.getMessage());
            return false;
        }
    }
}
