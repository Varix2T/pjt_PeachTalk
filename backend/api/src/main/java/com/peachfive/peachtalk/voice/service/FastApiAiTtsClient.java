package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

// 실제 FastAPI POST /tts 호출. peachtalk.ai.tts-client=fastapi 일 때 등록된다
// FastAPI가 GMS 음성 생성 → RunPod 음색 변환 → 비공개 S3 저장까지 하고 키를 돌려준다
// 로그는 남기지 않고 원인을 AiTtsException에 담아 던진다. 받는 쪽(합성 서비스)이 메시지 ID와 함께 남긴다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.tts-client", havingValue = "fastapi")
public class FastApiAiTtsClient implements AiTtsClient {

    private final RestClient restClient;

    public FastApiAiTtsClient(@Value("${peachtalk.ai.base-url}") String baseUrl,
                              @Value("${peachtalk.ai.tts.connect-timeout}") Duration connectTimeout,
                              @Value("${peachtalk.ai.tts.read-timeout}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout); // FastAPI가 기다리는 최대 시간(약 135초)보다 길어야 한다
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public AiTtsResponse synthesize(AiTtsRequest request) {
        AiTtsResponse response;
        try {
            response = restClient.post()
                    .uri("/tts")
                    .body(request)
                    .retrieve()   // 4xx·5xx면 예외를 던진다
                    .body(AiTtsResponse.class);
        } catch (RestClientResponseException e) {
            // FastAPI가 오류 상태로 응답함. 본문 {code, message}의 code를 원인으로 쓴다
            String code = fastApiCodeOf(e);
            throw new AiTtsException(code, "FastAPI /tts " + e.getStatusCode().value() + " " + code, e);
        } catch (RestClientException e) {
            // 응답을 못 받음: Spring이 기다리다 포기했거나, 연결·전송 실패, 본문을 읽지 못함
            String reason = isTimeout(e) ? AiTtsException.TIMEOUT : AiTtsException.CONNECTION_FAILED;
            throw new AiTtsException(reason, "FastAPI /tts 호출 실패: " + e.getMessage(), e);
        }

        if (response == null || response.storageKey() == null
                || !response.storageKey().startsWith(AiTtsResponse.KEY_PREFIX)) {
            throw new AiTtsException(AiTtsException.INVALID_RESPONSE,
                    "FastAPI /tts 응답 키가 올바르지 않음: " + (response == null ? null : response.storageKey()));
        }
        return response;
    }

    // 오류 본문이 {code, message}가 아니면 HTTP 상태로 대신한다
    private String fastApiCodeOf(RestClientResponseException e) {
        try {
            FastApiError error = e.getResponseBodyAs(FastApiError.class);
            if (error != null && error.code() != null && !error.code().isBlank()) {
                return error.code();
            }
        } catch (RuntimeException ignored) {
            // JSON이 아니거나 형식이 다름
        }
        return "HTTP_" + e.getStatusCode().value();
    }

    // 시간 초과는 본문을 읽는 도중에도 나서 다른 예외에 감싸여 올라온다. 원인을 끝까지 따라가 확인한다
    private boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    // FastAPI 공통 오류 본문
    private record FastApiError(String code, String message) {
    }
}
