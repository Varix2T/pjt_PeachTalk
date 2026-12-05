package com.peachfive.peachtalk.subscription.dto;

import java.util.List;

// CARD-1 내 카드 목록. 최근 등록 순. 카드가 없으면 빈 목록
public record CardListResponse(List<CardResponse> cards) {
}
