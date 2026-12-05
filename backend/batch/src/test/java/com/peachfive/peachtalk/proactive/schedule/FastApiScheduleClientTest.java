package com.peachfive.peachtalk.proactive.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 일정 API 호출 형식 (ai-service/docs/memory-context-contract.md 12.1). 실제 FastAPI 없이 가짜 서버로
 * 주소·쿼리 이름(snake_case)과 응답 읽기를 확인한다.
 */
class FastApiScheduleClientTest {

    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final FastApiScheduleClient client = new FastApiScheduleClient(builder, "/memory/schedules");

    @Test
    void 회원_캐릭터_기간을_쿼리로_보내고_일정_ID_버전_날짜_시각을_읽는다() {
        server.expect(requestTo(
                        "http://ai.test/memory/schedules?user_id=1&character_id=2&from=2026-11-12&to=2026-11-13"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "user_id": 1, "character_id": 2, "from_date": "2026-11-12", "to_date": "2026-11-13",
                          "facts": [
                            {"event_id": 100, "version_id": 7, "version": 2, "kind": "schedule", "content": "면접",
                             "event_date": "2026-11-12", "event_time": null, "event_state": "scheduled",
                             "source_message_id": 55, "pending_review": false},
                            {"event_id": 101, "version_id": 9, "version": 1, "kind": "schedule", "content": "병원",
                             "event_date": "2026-11-13", "event_time": "07:30", "event_state": "scheduled",
                             "source_message_id": 56, "pending_review": false}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        List<ScheduleFact> facts = client.findSchedules(1L, 2L, LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 13));

        assertThat(facts).containsExactly(
                new ScheduleFact(100L, 7L, LocalDate.of(2026, 11, 12), null),
                new ScheduleFact(101L, 9L, LocalDate.of(2026, 11, 13), LocalTime.of(7, 30)));
        server.verify();
    }

    @Test
    void 일정이_없으면_빈_목록이다() {
        server.expect(requestTo(
                        "http://ai.test/memory/schedules?user_id=1&character_id=2&from=2026-11-12&to=2026-11-13"))
                .andRespond(withSuccess("""
                        {"user_id": 1, "character_id": 2, "from_date": "2026-11-12", "to_date": "2026-11-13", "facts": []}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.findSchedules(1L, 2L, LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 13))).isEmpty();
    }

    @Test
    void 오류_응답이면_ScheduleClientException을_던진다() {
        server.expect(requestTo(
                        "http://ai.test/memory/schedules?user_id=1&character_id=2&from=2026-11-12&to=2026-11-13"))
                .andRespond(withServiceUnavailable());   // 503 DB_UNAVAILABLE

        assertThatThrownBy(() ->
                client.findSchedules(1L, 2L, LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 13)))
                .isInstanceOf(ScheduleClientException.class);
    }
}
