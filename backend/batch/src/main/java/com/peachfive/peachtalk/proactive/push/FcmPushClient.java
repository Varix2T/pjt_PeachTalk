package com.peachfive.peachtalk.proactive.push;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.SendResponse;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 실제 FCM(Firebase Cloud Messaging) 발송. peachtalk.push.client=fcm 일 때 등록된다.
 * 서비스 계정 키 파일(FCM_SERVICE_ACCOUNT_FILE)로 Firebase Admin SDK를 초기화한다. 키가 없으면 서버가 뜨지 않는다.
 * 토큰 여러 개는 sendEachForMulticast로 한 번에 보내고, 토큰별 응답에서 등록 해제된 토큰을 골라 돌려준다.
 */
@Component
@ConditionalOnProperty(name = "peachtalk.push.client", havingValue = "fcm")
public class FcmPushClient implements PushClient {

    private static final Logger log = LoggerFactory.getLogger(FcmPushClient.class);

    private final FirebaseMessaging messaging;

    public FcmPushClient(@Value("${peachtalk.push.fcm.service-account-file:}") String serviceAccountFile)
            throws IOException {
        if (serviceAccountFile == null || serviceAccountFile.isBlank()) {
            throw new IllegalStateException("PUSH_CLIENT=fcm이면 FCM_SERVICE_ACCOUNT_FILE(서비스 계정 키 파일 경로)이 필요합니다.");
        }
        try (InputStream in = new FileInputStream(serviceAccountFile)) {
            FirebaseOptions options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(in))
                    .build();
            // 테스트 등에서 같은 JVM에 두 번 초기화되지 않게 이미 있으면 재사용한다
            FirebaseApp app = FirebaseApp.getApps().isEmpty()
                    ? FirebaseApp.initializeApp(options)
                    : FirebaseApp.getInstance();
            this.messaging = FirebaseMessaging.getInstance(app);
        }
        log.info("FCM 푸시 클라이언트 준비됨 (서비스 계정 키: {})", serviceAccountFile);
    }

    @Override
    public PushSendResult send(List<String> tokens, PushNotification notification) {
        MulticastMessage message = MulticastMessage.builder()
                .addAllTokens(tokens)
                .setNotification(Notification.builder()
                        .setTitle(notification.title())
                        .setBody(notification.body())
                        .build())
                .putAllData(notification.data())
                // 채팅 알림은 바로 떠야 하므로 높은 우선순위 (절전 모드에서도 전달)
                .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH).build())
                .build();
        BatchResponse response;
        try {
            response = messaging.sendEachForMulticast(message);
        } catch (FirebaseMessagingException e) {
            // 인증·네트워크 등 요청 전체 실패. 토큰은 그대로 두고 호출한 쪽이 WARN만 남긴다
            throw new IllegalStateException("FCM 발송 요청 실패: " + e.getMessagingErrorCode(), e);
        }

        List<String> unregistered = new ArrayList<>();
        List<SendResponse> responses = response.getResponses();
        for (int i = 0; i < responses.size(); i++) {
            SendResponse each = responses.get(i);
            if (each.isSuccessful()) {
                continue;
            }
            MessagingErrorCode code = each.getException() != null ? each.getException().getMessagingErrorCode() : null;
            if (code == MessagingErrorCode.UNREGISTERED || code == MessagingErrorCode.INVALID_ARGUMENT) {
                // 앱 삭제·토큰 갱신으로 더 이상 쓸 수 없는 토큰. DB에서 지운다
                unregistered.add(tokens.get(i));
            } else {
                // 일시 오류(UNAVAILABLE·INTERNAL·QUOTA_EXCEEDED 등). 다음 선제발화 때 다시 시도된다
                log.warn("FCM 토큰 1건 발송 실패 (code={}): {}", code, each.getException() != null
                        ? each.getException().getMessage() : "원인 없음");
            }
        }
        return new PushSendResult(response.getSuccessCount(), unregistered);
    }
}
