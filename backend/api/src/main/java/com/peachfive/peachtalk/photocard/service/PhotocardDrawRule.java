package com.peachfive.peachtalk.photocard.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

// 포토카드 뽑기 규칙 (S15P31C109-379). DB를 모르는 순수 계산이라 테스트하기 쉽다
// ① 등급 확률로 등급을 정한다 → ② 그 등급의 "아직 없는 카드" 중 하나를 같은 확률로 고른다
// 뽑힌 등급의 카드를 다 모았으면 아래 등급(rank가 큰 쪽)부터, 없으면 위 등급에서 찾는다
// 줄 카드가 하나도 없으면(전부 모음, 확률 미설정) 빈 값을 돌려준다
public final class PhotocardDrawRule {

    private PhotocardDrawRule() {
    }

    // 등급 하나의 뽑기 재료. rank: 1이 가장 높은 등급. unownedCardIds: 이 등급에서 회원이 아직 없는 카드
    public record GradePool(String gradeCode, int rank, BigDecimal ratePercent, List<Long> unownedCardIds) {
    }

    public static Optional<Long> draw(List<GradePool> pools, RandomGenerator random) {
        // 확률이 0이거나 정해지지 않은 등급은 관리자가 꺼 둔 것으로 보고, 대신 찾을 때도 쓰지 않는다
        List<GradePool> active = pools.stream()
                .filter(pool -> pool.ratePercent() != null && pool.ratePercent().signum() > 0)
                .sorted(Comparator.comparingInt(GradePool::rank))
                .toList();
        if (active.isEmpty()) {
            return Optional.empty();
        }
        GradePool picked = pickGrade(active, random);
        return fallbackOrder(active, picked).stream()
                .filter(pool -> !pool.unownedCardIds().isEmpty())
                .findFirst()
                .map(pool -> pool.unownedCardIds().get(random.nextInt(pool.unownedCardIds().size())));
    }

    // 0 이상 합계 미만의 수 하나를 뽑아, 등급을 차례로 지나가며 그 수가 들어가는 구간의 등급을 고른다
    // 예) 전설 5 · 희귀 10 · 일반 85 → 0~5 전설, 5~15 희귀, 15~100 일반
    private static GradePool pickGrade(List<GradePool> active, RandomGenerator random) {
        double total = active.stream().mapToDouble(pool -> pool.ratePercent().doubleValue()).sum();
        double point = random.nextDouble() * total;
        double upper = 0;
        for (GradePool pool : active) {
            upper += pool.ratePercent().doubleValue();
            if (point < upper) {
                return pool;
            }
        }
        return active.getLast(); // 소수 계산 오차로 끝까지 온 경우
    }

    // 뽑힌 등급 → 아래 등급(가까운 것부터) → 위 등급(가까운 것부터)
    private static List<GradePool> fallbackOrder(List<GradePool> active, GradePool picked) {
        List<GradePool> lower = active.stream()
                .filter(pool -> pool.rank() > picked.rank())
                .toList();
        List<GradePool> higher = active.stream()
                .filter(pool -> pool.rank() < picked.rank())
                .sorted(Comparator.comparingInt(GradePool::rank).reversed())
                .toList();
        return java.util.stream.Stream.of(List.of(picked), lower, higher)
                .flatMap(List::stream)
                .toList();
    }
}
