package com.peachfive.peachtalk.proactive.push;

import java.util.Map;

/**
 * 보낼 푸시 한 건. 알림 제목·본문과, 앱이 알림을 눌렀을 때 쓸 데이터(문자열 맵).
 *
 * @param title 알림 제목 (캐릭터 이름)
 * @param body  알림 본문 (메시지 앞부분)
 * @param data  conversationId·characterId·messageId. FCM data는 문자열만 허용한다
 */
public record PushNotification(String title, String body, Map<String, String> data) {
}
