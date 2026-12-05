package com.peachfive.peachtalk.subscription.service;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 토스 카드사 코드(card.issuerCode) → 화면에 보여 줄 카드사 이름
// API 버전 2024-06-01부터 빌링키 발급·결제 응답에 카드사 이름(cardCompany)이 없어 코드로 바꿔야 한다
// 코드표: https://docs.tosspayments.com/codes/org-codes (2026-11-02 기준)
final class TossCardCompany {

    private static final Logger log = LoggerFactory.getLogger(TossCardCompany.class);

    static final String UNKNOWN = "기타 카드";

    private static final Map<String, String> NAMES = Map.ofEntries(
            // 국내
            Map.entry("11", "국민"),
            Map.entry("15", "카카오뱅크"),
            Map.entry("21", "하나"),
            Map.entry("24", "토스뱅크"),
            Map.entry("30", "산업"),
            Map.entry("31", "BC"),
            Map.entry("33", "우리"),
            Map.entry("W1", "우리"),
            Map.entry("34", "수협"),
            Map.entry("35", "전북"),
            Map.entry("36", "씨티"),
            Map.entry("37", "우체국"),
            Map.entry("38", "새마을"),
            Map.entry("39", "저축"),
            Map.entry("3A", "케이뱅크"),
            Map.entry("3K", "기업BC"),
            Map.entry("41", "신한"),
            Map.entry("42", "제주"),
            Map.entry("46", "광주"),
            Map.entry("51", "삼성"),
            Map.entry("61", "현대"),
            Map.entry("62", "신협"),
            Map.entry("71", "롯데"),
            Map.entry("91", "농협"),
            // 해외
            Map.entry("3C", "유니온페이"),
            Map.entry("4J", "JCB"),
            Map.entry("4M", "마스터"),
            Map.entry("4V", "비자"),
            Map.entry("6D", "다이너스"),
            Map.entry("7A", "아멕스")
    );

    private TossCardCompany() {
    }

    // 코드가 없으면 null, 표에 없는 코드면 "기타 카드" (토스가 코드를 추가했을 수 있어 WARN으로 알린다)
    static String nameOf(String issuerCode) {
        if (issuerCode == null) {
            return null;
        }
        String name = NAMES.get(issuerCode);
        if (name == null) {
            log.warn("토스 카드사 코드표에 없는 코드: {}", issuerCode);
            return UNKNOWN;
        }
        return name;
    }
}
