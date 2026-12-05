package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.proactive.ProactiveRequest.Trigger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** /proactive 요청의 trigger가 계약대로 JSON이 되는지 (설계 5절). 트리거 종류에 없는 칸은 보내지 않는다 */
class ProactiveRequestJsonTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void IDLE_트리거는_type과_idleHours만_보낸다() {
        assertThat(mapper.writeValueAsString(Trigger.idle(5)))
                .isEqualTo("{\"type\":\"IDLE\",\"idleHours\":5}");
    }

    @Test
    void SCHEDULE_트리거는_type과_eventId_versionId만_보낸다() {
        assertThat(mapper.writeValueAsString(Trigger.schedule(100, 7)))
                .isEqualTo("{\"type\":\"SCHEDULE\",\"eventId\":100,\"versionId\":7}");
    }
}
