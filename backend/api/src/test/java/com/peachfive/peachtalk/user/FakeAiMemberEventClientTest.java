package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.user.service.AiMemberEventClient;
import com.peachfive.peachtalk.user.service.FakeAiMemberEventClient;
import com.peachfive.peachtalk.user.service.FakeAiMemberEventClient.WithdrawalNotice;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

// 회원 탈퇴 알림 가짜 구현: 받은 알림을 기록하는지, 설정값에 따라 등록되는지 (앱 전체는 띄우지 않음)
class FakeAiMemberEventClientTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(FakeAiMemberEventClient.class);

    @Test
    void notifyWithdrawn_recordsNotice() {
        FakeAiMemberEventClient client = new FakeAiMemberEventClient();
        OffsetDateTime withdrawnAt = OffsetDateTime.now();

        client.notifyWithdrawn(101L, withdrawnAt);

        assertThat(client.withdrawalNotices()).containsExactly(new WithdrawalNotice(101L, withdrawnAt));
        assertThat(client.wasNotifiedWithdrawn(101L)).isTrue();
        assertThat(client.wasNotifiedWithdrawn(102L)).isFalse();
    }

    @Test
    void withoutSetting_usesFakeClient() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(AiMemberEventClient.class);
            assertThat(context).getBean(AiMemberEventClient.class).isInstanceOf(FakeAiMemberEventClient.class);
        });
    }

    @Test
    void settingFake_usesFakeClient() {
        runner.withPropertyValues("peachtalk.ai.member-event-client=fake").run(context ->
                assertThat(context).getBean(AiMemberEventClient.class).isInstanceOf(FakeAiMemberEventClient.class));
    }

    @Test
    void otherSetting_doesNotRegisterFake() {
        // fastapi 구현이 추가되면 그쪽이 등록되어야 하므로, 가짜는 빠져야 한다
        runner.withPropertyValues("peachtalk.ai.member-event-client=fastapi").run(context ->
                assertThat(context).doesNotHaveBean(FakeAiMemberEventClient.class));
    }
}
