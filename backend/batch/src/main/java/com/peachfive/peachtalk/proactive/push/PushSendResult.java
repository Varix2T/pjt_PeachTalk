package com.peachfive.peachtalk.proactive.push;

import java.util.List;

/**
 * 멀티캐스트 발송 결과.
 *
 * @param successCount       전달 요청이 받아들여진 토큰 수
 * @param unregisteredTokens FCM이 "등록 해제됨·잘못된 토큰"으로 답한 토큰. 호출한 쪽이 DB에서 지운다
 */
public record PushSendResult(int successCount, List<String> unregisteredTokens) {
}
