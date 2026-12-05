package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

// 실제 FastAPI POST /chat 호출. peachtalk.ai.client=fastapi 일 때 등록된다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.client", havingValue = "fastapi")
public class FastApiAiClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(FastApiAiClient.class);

    private final RestClient restClient;

    public FastApiAiClient(@Value("${peachtalk.ai.base-url}") String baseUrl,
                           @Value("${peachtalk.ai.connect-timeout}") Duration connectTimeout,
                           @Value("${peachtalk.ai.read-timeout}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout); // 답변 생성이 이 시간을 넘으면 포기한다
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public AiChatResponse chat(AiChatRequest request) {
        try {
            AiChatResponse response = restClient.post()
                    .uri("/chat")
                    .body(request)
                    .retrieve()   // 4xx·5xx면 예외를 던진다
                    .body(AiChatResponse.class);
            if (response == null || response.result() == null) {
                throw new BusinessException(ErrorCode.AI_SERVICE_ERROR);
            }
            return response;
        } catch (RestClientException e) {
            // 연결 실패, 응답 시간 초과, FastAPI 오류 상태 응답, 본문을 읽지 못함
            log.warn("FastAPI 호출 실패: {}", e.getMessage());
            throw new BusinessException(
                    isTimeout(e) || isFastApiTimeout(e) ? ErrorCode.AI_TIMEOUT : ErrorCode.AI_SERVICE_ERROR);
        }
    }

    // FastAPI가 자기 시간 제한을 넘겨 먼저 504로 응답한 경우 (S15P31C109-244). 그 밖의 오류 상태는 AI 서비스 오류
    private boolean isFastApiTimeout(RestClientException e) {
        return e instanceof RestClientResponseException response
                && response.getStatusCode().isSameCodeAs(HttpStatus.GATEWAY_TIMEOUT);
    }

    // Spring이 기다리다 포기한 경우. 시간 초과는 본문을 읽는 도중에도 나서 다른 예외에 감싸여 올라온다. 원인을 끝까지 따라가 확인한다
    private boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
