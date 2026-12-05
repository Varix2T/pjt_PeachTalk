import { Platform } from 'react-native';
import { API_CONFIG, getSessionVersion, subscribeSession } from './apiConfig';
import { apiRequest } from './apiClient';

/**
 * 푸시 알림 (S15P31C109-280, 설계: backend/docs/proactive-message.md 10절)
 * 1. 로그인·자동 로그인 뒤 FCM 기기 토큰을 받아 서버에 등록한다 (POST /members/me/push-tokens)
 * 2. 로그아웃 직전에 그 토큰을 서버에서 지운다 (DELETE). 탈퇴는 서버가 지운다
 * 3. 알림을 누르면 data.characterId를 "열 채팅방"으로 기억한다. 실제 이동은 AppNavigator가 한다
 *    (로그인·캐릭터 목록이 준비돼야 이동할 수 있어서)
 *
 * Expo Go(Android)는 SDK 53부터 원격 푸시를 지원하지 않는다. 그래서 expo-notifications는 개발용 빌드
 * (npx expo run:android)에서만 불러온다. Expo Go·웹에서는 모든 함수가 아무것도 하지 않는다.
 */

// app.json의 expo-notifications defaultChannel과 같아야 한다. 서버가 채널을 지정하지 않은 알림이 여기로 온다
const CHANNEL_ID = 'default';
// 로그아웃이 오래 걸리지 않게 짧게 끊는다. 실패해도 다음 로그인에서 다른 회원이 등록하면 서버가 옮긴다
const UNREGISTER_TIMEOUT_MS = 3000;

type NotificationsModule = typeof import('expo-notifications');
type NotificationResponse = import('expo-notifications').NotificationResponse;

let notificationsModule: NotificationsModule | null | undefined;
let registeredToken: string | null = null;
let tokenSubscription: { remove(): void } | null = null;
let pendingCharacterId: string | null = null;
let openChatListener: (() => void) | null = null;

function isPushSupported(): boolean {
  if (Platform.OS !== 'android' && Platform.OS !== 'ios') return false;
  const constants = require('expo-constants') as typeof import('expo-constants');
  return constants.default.executionEnvironment !== constants.ExecutionEnvironment.StoreClient;
}

// 지원하는 환경에서만 한 번 불러온다. Expo Go에서 불러오기만 해도 경고가 뜨기 때문이다
function notifications(): NotificationsModule | null {
  if (notificationsModule === undefined) {
    notificationsModule = isPushSupported() ? require('expo-notifications') as NotificationsModule : null;
  }
  return notificationsModule;
}

// 로그아웃·탈퇴·세션 만료로 로그인이 풀리면 기억해 둔 토큰을 잊는다 (다음 로그인에서 다시 등록)
subscribeSession(() => {
  if (API_CONFIG.authToken) return;
  registeredToken = null;
  tokenSubscription?.remove();
  tokenSubscription = null;
});

async function sendToken(token: string): Promise<void> {
  await apiRequest('/members/me/push-tokens', {
    method: 'POST', json: { token, platform: Platform.OS === 'ios' ? 'IOS' : 'ANDROID' },
  });
  registeredToken = token;
}

/** 알림 데이터의 characterId. 서버 ID(숫자 문자열)가 아니면 null */
export function characterIdFromNotification(response: NotificationResponse): string | null {
  const content = response.notification.request.content.data as Record<string, unknown> | null | undefined;
  const trigger = response.notification.request.trigger as { remoteMessage?: { data?: Record<string, unknown> } } | null;
  const value = content?.characterId ?? trigger?.remoteMessage?.data?.characterId;
  const id = typeof value === 'number' ? String(value) : value;
  return typeof id === 'string' && /^\d+$/.test(id) ? id : null;
}

/** 알림으로 열 채팅방을 꺼낸다 (한 번 꺼내면 비워진다). AppNavigator가 이동할 수 있을 때 부른다 */
export function takePendingChat(): string | null {
  const characterId = pendingCharacterId;
  pendingCharacterId = null;
  return characterId;
}

/** 알림을 눌러 열 채팅방이 생기면 부를 함수. AppNavigator가 등록한다. 해제 함수를 돌려준다 */
export function setOpenChatListener(listener: () => void): () => void {
  openChatListener = listener;
  return () => { if (openChatListener === listener) openChatListener = null; };
}

// 앱이 꺼져 있다가 알림으로 열린 경우 AppNavigator가 아직 없다. 기억만 해 두고, AppNavigator가 준비되면 꺼내 간다
export function openFromResponse(response: NotificationResponse, defaultAction: string): void {
  if (response.actionIdentifier !== defaultAction) return;
  const characterId = characterIdFromNotification(response);
  if (!characterId) return;
  pendingCharacterId = characterId;
  openChatListener?.();
}

export const pushService = {
  /**
   * 기기 토큰을 서버에 등록한다. 로그인·회원가입·자동 로그인 뒤 부른다. 실패해도 앱 사용에는 영향이 없다.
   * 알림 권한을 거절했으면 등록하지 않는다 (보내도 표시되지 않는다). 나중에 허용하면 다음 실행 때 등록된다.
   */
  async register(): Promise<void> {
    const N = notifications();
    if (!N) return;
    const version = getSessionVersion();
    try {
      // Android 13+는 채널이 하나 있어야 권한 창이 뜬다. 채팅 알림은 바로 보이도록 중요도 높음
      if (Platform.OS === 'android') {
        await N.setNotificationChannelAsync(CHANNEL_ID, { name: '새 메시지', importance: N.AndroidImportance.HIGH });
      }
      const permission = await N.requestPermissionsAsync();
      if (!permission.granted) return;
      const { data } = await N.getDevicePushTokenAsync();
      if (getSessionVersion() !== version || typeof data !== 'string' || !data) return;
      await sendToken(data);
      // FCM 토큰은 앱 재설치·데이터 삭제·주기적 갱신으로 바뀐다. 바뀌면 다시 등록한다
      tokenSubscription ??= N.addPushTokenListener(({ data: next }) => {
        if (typeof next === 'string' && next && API_CONFIG.authToken) void sendToken(next).catch(() => {});
      });
    } catch {
      // 푸시는 부가 기능이다. 서버·권한·FCM 오류로 로그인 흐름을 막지 않는다
    }
  },

  /** 로그아웃 직전에 부른다 (Access Token이 아직 있어야 한다). 실패해도 로그아웃은 진행한다 */
  async unregister(): Promise<void> {
    const token = registeredToken;
    if (!token) return;
    registeredToken = null;
    try {
      await apiRequest(`/members/me/push-tokens/${encodeURIComponent(token)}`, {
        method: 'DELETE', timeoutMs: UNREGISTER_TIMEOUT_MS,
      });
    } catch {
      // 서버에 남은 토큰은 다른 회원이 같은 기기로 로그인하면 옮겨지고, 탈퇴하면 지워진다
    }
  },

  /**
   * 앱 시작 때 한 번 부른다. 앱이 꺼져 있을 때 누른 알림과 켜져 있을 때 누른 알림을 모두 처리하고,
   * 앱을 보고 있을 때 온 알림도 배너로 보여 준다. 정리 함수를 돌려준다.
   */
  listenForNotificationOpens(): () => void {
    const N = notifications();
    if (!N) return () => {};
    N.setNotificationHandler({
      handleNotification: async () => ({
        shouldShowBanner: true, shouldShowList: true, shouldPlaySound: true, shouldSetBadge: false,
      }),
    });
    const handle = (response: NotificationResponse) => {
      openFromResponse(response, N.DEFAULT_ACTION_IDENTIFIER);
      N.clearLastNotificationResponse(); // 다시 열 때 같은 알림으로 또 이동하지 않게
    };
    const launched = N.getLastNotificationResponse();
    if (launched) handle(launched);
    const subscription = N.addNotificationResponseReceivedListener(handle);
    return () => subscription.remove();
  },
};
