package com.peachfive.peachtalk.admin.dto;

import java.math.BigDecimal;
import java.util.List;

// 한 캐릭터의 포토카드 관리 화면에 필요한 것 전부 (GET /api/admin/characters/{id}/photocards, S15P31C109-381)
// photocards: 높은 등급이 먼저, 같은 등급 안에서는 등록한 순서
// gradeRates: 모든 등급을 높은 순서로. 등급을 고르는 목록과 확률 입력 칸을 이것으로 그린다
public record AdminPhotocardsResponse(
        List<AdminPhotocardResponse> photocards,
        List<GradeRate> gradeRates) {

    // ratePercent: 등장 확률(%). 아직 정하지 않았으면 null (이 캐릭터는 포토카드가 지급되지 않는다)
    // cardCount: 이 등급에 등록된 카드 수
    public record GradeRate(String gradeCode, String gradeName, BigDecimal ratePercent, long cardCount) {
    }
}
