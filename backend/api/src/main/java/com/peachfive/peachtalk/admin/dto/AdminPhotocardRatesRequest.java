package com.peachfive.peachtalk.admin.dto;

import java.math.BigDecimal;
import java.util.List;

// 캐릭터의 등급 확률 저장 요청 (PUT /api/admin/characters/{id}/photocard-rates, S15P31C109-381)
// 모든 등급을 한 번씩 보내고 합이 100이어야 한다. 값 확인은 서비스가 한다
public record AdminPhotocardRatesRequest(List<Rate> rates) {

    public record Rate(String gradeCode, BigDecimal ratePercent) {
    }
}
