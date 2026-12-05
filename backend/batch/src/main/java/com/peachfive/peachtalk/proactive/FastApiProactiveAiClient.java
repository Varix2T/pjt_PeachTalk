package com.peachfive.peachtalk.proactive;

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

// 실제 FastAPI POST /proactive 호출. peachtalk.ai.client=fastapi 일 때 등록된다. api의 FastApiAiClient와 같은 구조
@Component
@ConditionalOnProperty(name = "peachtalk.ai.client", havingValue = "fastapi")
public class FastApiProactiveAiClient implements ProactiveAiClient {

    private static final Logger log = LoggerFactory.getLogger(FastApiProactiveAiClient.class);

    private final RestClient restClient;
    private final String path;

    public FastApiProactiveAiClient(@Value("${peachtalk.ai.base-url}") String baseUrl,
                                    @Value("${peachtalk.ai.proactive-path}") String path,
                                    @Value("${peachtalk.ai.connect-timeout}") Duration connectTimeout,
                                    @Value("${peachtalk.ai.read-timeout}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout); // 생성이 이 시간을 넘으면 포기하고 계획을 닫는다
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        this.path = path;
    }

    @Override
    public ProactiveResponse generate(ProactiveRequest request) {
        try {
            ProactiveResponse response = restClient.post()
                    .uri(path)
                    .body(request)
                    .retrieve()   // 4xx·5xx면 예외를 던진다
                    .body(ProactiveResponse.class);
            if (response == null || response.result() == null) {
                throw new ProactiveAiException("FastAPI 응답에 result가 없음", false, null);
            }
            return response;
        } catch (RestClientException e) {
            // 연결 실패, 응답 시간 초과, FastAPI 오류 상태 응답(422·502·503·504), 본문을 읽지 못함
            boolean timeout = isTimeout(e) || isFastApiTimeout(e);
            log.warn("FastAPI 선제발화 호출 실패 (timeout={}): {}", timeout, e.getMessage());
            throw new ProactiveAiException("FastAPI 선제발화 호출 실패", timeout, e);
        }
    }

    // FastAPI가 자기 시간 제한을 넘겨 먼저 504로 응답한 경우
    private static boolean isFastApiTimeout(RestClientException e) {
        return e instanceof RestClientResponseException response
                && response.getStatusCode().isSameCodeAs(HttpStatus.GATEWAY_TIMEOUT);
    }

    // Spring이 기다리다 포기한 경우. 원인을 끝까지 따라가 확인한다
    private static boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
