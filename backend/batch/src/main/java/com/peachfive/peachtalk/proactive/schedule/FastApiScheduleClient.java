package com.peachfive.peachtalk.proactive.schedule;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

// 실제 FastAPI GET /memory/schedules 호출. peachtalk.ai.schedule-client=fastapi 일 때 등록된다.
// FastApiProactiveAiClient와 같은 구조. 이 API는 기억 모듈 것이라 /proactive(camelCase)와 달리 snake_case다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.schedule-client", havingValue = "fastapi")
public class FastApiScheduleClient implements ScheduleClient {

    private static final Logger log = LoggerFactory.getLogger(FastApiScheduleClient.class);

    private final RestClient restClient;
    private final String path;

    @Autowired
    public FastApiScheduleClient(@Value("${peachtalk.ai.base-url}") String baseUrl,
                                 @Value("${peachtalk.ai.schedules-path}") String path,
                                 @Value("${peachtalk.ai.connect-timeout}") Duration connectTimeout,
                                 @Value("${peachtalk.ai.read-timeout}") Duration readTimeout) {
        this(RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory(connectTimeout, readTimeout)), path);
    }

    // 테스트가 가짜 서버(MockRestServiceServer)를 붙인 builder를 넣을 수 있게 나눈 생성자
    FastApiScheduleClient(RestClient.Builder builder, String path) {
        this.restClient = builder.build();
        this.path = path;
    }

    private static SimpleClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return requestFactory;
    }

    @Override
    public List<ScheduleFact> findSchedules(long userId, long characterId, LocalDate from, LocalDate to) {
        try {
            SchedulesResponse response = restClient.get()
                    .uri(builder -> builder.path(path)
                            .queryParam("user_id", userId)
                            .queryParam("character_id", characterId)
                            .queryParam("from", from)   // YYYY-MM-DD
                            .queryParam("to", to)
                            .build())
                    .retrieve()   // 4xx·5xx면 예외를 던진다
                    .body(SchedulesResponse.class);
            if (response == null || response.facts() == null) {
                return List.of();
            }
            return response.facts().stream()
                    .map(fact -> new ScheduleFact(fact.eventId(), fact.versionId(), fact.eventDate(), fact.eventTime()))
                    .toList();
        } catch (RestClientException e) {
            // 연결 실패, 응답 시간 초과, FastAPI 오류 응답(422·503 DB_UNAVAILABLE), 본문을 읽지 못함
            log.warn("FastAPI 일정 조회 실패: user={}, character={}, {}", userId, characterId, e.getMessage());
            throw new ScheduleClientException("FastAPI 일정 조회 실패", e);
        }
    }

    // 응답 본문 중 배치가 쓰는 값만 받는다. 나머지 필드(content·kind 등)는 무시한다
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SchedulesResponse(List<Fact> facts) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Fact(@JsonProperty("event_id") long eventId,
                    @JsonProperty("version_id") long versionId,
                    @JsonProperty("event_date") LocalDate eventDate,
                    @JsonProperty("event_time") LocalTime eventTime) {   // "HH:MM" 또는 null
        }
    }
}
