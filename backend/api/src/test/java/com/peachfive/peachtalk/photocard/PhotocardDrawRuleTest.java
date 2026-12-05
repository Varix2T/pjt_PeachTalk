package com.peachfive.peachtalk.photocard;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.photocard.service.PhotocardDrawRule;
import com.peachfive.peachtalk.photocard.service.PhotocardDrawRule.GradePool;
import java.math.BigDecimal;
import java.util.List;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

// 포토카드 뽑기 규칙 (S15P31C109-379). DB 없이 규칙만 확인한다
// 무작위 값을 테스트가 정해 줘서 결과가 매번 같다
class PhotocardDrawRuleTest {

    // 등급을 고를 때 쓰는 수(0 이상 1 미만)와 카드를 고를 때 쓰는 순번을 정해 주는 가짜 무작위
    private static RandomGenerator fixed(double gradePoint, int cardIndex) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                return 0;
            }

            @Override
            public double nextDouble() {
                return gradePoint;
            }

            @Override
            public int nextInt(int bound) {
                return cardIndex;
            }
        };
    }

    private static GradePool legendary(Long... cards) {
        return new GradePool("LEGENDARY", 1, new BigDecimal("5"), List.of(cards));
    }

    private static GradePool rare(Long... cards) {
        return new GradePool("RARE", 2, new BigDecimal("10"), List.of(cards));
    }

    private static GradePool common(Long... cards) {
        return new GradePool("COMMON", 3, new BigDecimal("85"), List.of(cards));
    }

    // 전설 5 · 희귀 10 · 일반 85 → 0~5% 전설, 5~15% 희귀, 15~100% 일반
    @ParameterizedTest
    @CsvSource({
            "0.00, 1",
            "0.049, 1",
            "0.05, 2",
            "0.149, 2",
            "0.15, 3",
            "0.999, 3",
    })
    void draw_picksGradeByRate(double gradePoint, long expectedCard) {
        List<GradePool> pools = List.of(legendary(1L), rare(2L), common(3L));

        assertThat(PhotocardDrawRule.draw(pools, fixed(gradePoint, 0))).contains(expectedCard);
    }

    @Test
    void draw_picksOneOfUnownedCardsInGrade() {
        List<GradePool> pools = List.of(legendary(1L), rare(21L, 22L, 23L), common(3L));

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.10, 2))).contains(23L);
    }

    @Test
    void draw_gradeAllCollected_fallsToLowerGradeFirst() {
        List<GradePool> pools = List.of(legendary(1L), rare(), common(3L));

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.10, 0))).contains(3L);
    }

    @Test
    void draw_noLowerGradeLeft_fallsToNearestHigherGrade() {
        List<GradePool> pools = List.of(legendary(1L), rare(2L), common());

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.50, 0))).contains(2L);
    }

    @Test
    void draw_allCollected_returnsEmpty() {
        List<GradePool> pools = List.of(legendary(), rare(), common());

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.50, 0))).isEmpty();
    }

    // 확률을 정하지 않은 캐릭터
    @Test
    void draw_noRates_returnsEmpty() {
        assertThat(PhotocardDrawRule.draw(List.of(), fixed(0.50, 0))).isEmpty();
    }

    // 확률 0%인 등급은 직접 뽑히지도 않고, 다른 등급을 다 모았을 때 대신 주지도 않는다
    @Test
    void draw_zeroRateGrade_isNeverUsed() {
        GradePool disabledLegendary = new GradePool("LEGENDARY", 1, BigDecimal.ZERO, List.of(1L));
        List<GradePool> pools = List.of(disabledLegendary, rare(), common());

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.00, 0))).isEmpty();
    }

    // 합이 100이 아니어도 비율대로 뽑는다 (희귀 10 : 일반 30 → 앞 25%가 희귀)
    @Test
    void draw_ratesNotSummingTo100_areUsedAsRatio() {
        List<GradePool> pools = List.of(
                new GradePool("RARE", 2, new BigDecimal("10"), List.of(2L)),
                new GradePool("COMMON", 3, new BigDecimal("30"), List.of(3L)));

        assertThat(PhotocardDrawRule.draw(pools, fixed(0.24, 0))).contains(2L);
        assertThat(PhotocardDrawRule.draw(pools, fixed(0.26, 0))).contains(3L);
    }
}
