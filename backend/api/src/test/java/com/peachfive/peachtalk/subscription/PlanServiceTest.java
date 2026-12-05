package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import com.peachfive.peachtalk.subscription.dto.PlanListResponse;
import com.peachfive.peachtalk.subscription.dto.PlanResponse;
import com.peachfive.peachtalk.subscription.service.PlanService;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 플랜 목록 (SUB-1). 가격·한도가 코드가 아니라 DB에서 나오는지 확인한다
// @Transactional: 테스트에서 바꾼 plans·plan_limits는 끝나면 롤백된다
@SpringBootTest
@Transactional
class PlanServiceTest {

    @Autowired private PlanService planService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    // DB를 직접 바꾼 뒤 JPA가 기억해 둔 옛 값을 비운다
    private void sql(String sql, Object... args) {
        jdbcTemplate.update(sql, args);
        entityManager.clear();
    }

    private static PlanResponse plan(PlanListResponse response, String code) {
        return response.plans().stream().filter(p -> p.planCode().equals(code)).findFirst().orElseThrow();
    }

    private static List<String> codes(PlanListResponse response) {
        return response.plans().stream().map(PlanResponse::planCode).toList();
    }

    @Test
    void returnsSeedPlans_inPriceOrder_withChatDailyLimit() {
        PlanListResponse response = planService.getPlans();

        assertThat(codes(response)).containsSubsequence("FREE", "PRO", "MAX");
        assertThat(response.plans()).extracting(PlanResponse::monthlyPrice).isSorted();
        PlanResponse free = plan(response, "FREE");
        assertThat(free.name()).isEqualTo("Free");
        assertThat(free.monthlyPrice()).isZero();
        assertThat(free.limits()).containsEntry("chatDaily", 20);
        assertThat(plan(response, "PRO").limits()).containsEntry("chatDaily", 100);
        assertThat(plan(response, "MAX").limits()).containsEntry("chatDaily", 250);
    }

    @Test
    void readsPriceAndLimitFromDb() {
        sql("UPDATE plans SET monthly_price = 5900 WHERE code = 'PRO'");
        sql("UPDATE plan_limits SET limit_value = 120 WHERE plan_code = 'PRO' AND limit_type = 'CHAT_DAILY'");

        PlanResponse pro = plan(planService.getPlans(), "PRO");

        assertThat(pro.monthlyPrice()).isEqualTo(5900);
        assertThat(pro.limits()).containsEntry("chatDaily", 120);
    }

    @Test
    void excludesInactivePlan() {
        sql("UPDATE plans SET active = false WHERE code = 'MAX'");

        assertThat(codes(planService.getPlans())).doesNotContain("MAX");
    }

    @Test
    void newPlan_withoutLimitRows_hasEmptyLimits_andIsOrderedByPrice() {
        sql("INSERT INTO plans (code, name, monthly_price) VALUES ('TEST_LITE', 'Lite', 1000)");

        PlanListResponse response = planService.getPlans();

        assertThat(codes(response)).containsSubsequence("FREE", "TEST_LITE", "PRO");
        assertThat(plan(response, "TEST_LITE").limits()).isEmpty();
    }

    // 음성 한도 (V17, S15P31C109-314). FREE는 행이 없어 음성 미제공
    @Test
    void ttsDaily_onlyForProAndMax() {
        PlanListResponse response = planService.getPlans();

        assertThat(plan(response, "FREE").limits()).doesNotContainKey("ttsDaily");
        assertThat(plan(response, "PRO").limits()).containsEntry("ttsDaily", 80);
        assertThat(plan(response, "MAX").limits()).containsEntry("ttsDaily", 240);
    }

    // 아직 시드에 없는 한도 종류(선제발화)를 넣으면 코드 변경 없이 camelCase 키로 나온다. 순서는 LimitType 선언 순
    @Test
    void newLimitType_appearsAsCamelCaseKey_withoutCodeChange() {
        sql("INSERT INTO plan_limits (plan_code, limit_type, limit_value) VALUES ('PRO', 'PROACTIVE_DAILY', 30)");

        PlanResponse pro = plan(planService.getPlans(), "PRO");

        assertThat(pro.limits()).containsExactly(
                entry("chatDaily", 100), entry("ttsDaily", 80), entry("proactiveDaily", 30));
    }
}
