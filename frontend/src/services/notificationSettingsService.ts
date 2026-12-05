import AsyncStorage from '@react-native-async-storage/async-storage';
import { ApiError, apiRequest } from './apiClient';
import { getSessionVersion } from './apiConfig';
import { invalidResponse, record } from './apiValidation';

/**
 * 알림 설정 (GET·PATCH /members/me/notification-settings, S15P31C109-280)
 * - pushEnabled: "새 메시지 수신 알림". 끄면 캐릭터 메시지는 그대로 오고 푸시만 오지 않는다
 * - proactiveEnabled: "캐릭터 선제 발화 알림". 끄면 캐릭터가 먼저 말을 거는 메시지 자체를 만들지 않는다
 */
export interface NotificationSettings {
  pushEnabled: boolean;
  proactiveEnabled: boolean;
}

function parseSettings(value: unknown): NotificationSettings {
  const data = record(value);
  if (typeof data.pushEnabled !== 'boolean' || typeof data.proactiveEnabled !== 'boolean') return invalidResponse();
  return { pushEnabled: data.pushEnabled, proactiveEnabled: data.proactiveEnabled };
}

const pauseKey = (memberId: string) => `notification-pause-${memberId}`;
let pendingWrite: Promise<NotificationSettings> | null = null;

function enqueueWrite(write: (session: number) => Promise<NotificationSettings>): Promise<NotificationSettings> {
  const session = getSessionVersion();
  const request = Promise.resolve(pendingWrite).catch(() => {}).then(() => {
    if (getSessionVersion() !== session) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    return write(session);
  });
  pendingWrite = request;
  void request.finally(() => { if (pendingWrite === request) pendingWrite = null; }).catch(() => {});
  return request;
}

async function readPauseSettings(memberId: string): Promise<NotificationSettings | null> {
  const raw = await AsyncStorage.getItem(pauseKey(memberId));
  if (!raw) return null;
  try {
    return parseSettings(JSON.parse(raw));
  } catch {
    await AsyncStorage.removeItem(pauseKey(memberId));
    return null;
  }
}

export const notificationSettingsService = {
  async getSettings(): Promise<NotificationSettings> {
    const session = getSessionVersion();
    await pendingWrite?.catch(() => {});
    if (getSessionVersion() !== session) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    return parseSettings(await apiRequest('/members/me/notification-settings'));
  },
  async getState(memberId: string): Promise<{ settings: NotificationSettings; paused: boolean }> {
    const session = getSessionVersion();
    const settings = await notificationSettingsService.getSettings();
    const previous = await readPauseSettings(memberId);
    const paused = previous !== null && !settings.pushEnabled && !settings.proactiveEnabled;
    // 다른 기기 등에서 알림을 다시 켰으면 그 설정을 현재 값으로 사용한다.
    if (previous && !paused) await AsyncStorage.removeItem(pauseKey(memberId));
    if (getSessionVersion() !== session) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    return { settings, paused };
  },
  /** 바꿀 값만 보낸다. 서버가 돌려준 전체 설정을 화면에 반영한다. */
  updateSettings(patch: Partial<NotificationSettings>): Promise<NotificationSettings> {
    return enqueueWrite(async () => parseSettings(await apiRequest('/members/me/notification-settings', { method: 'PATCH', json: patch })));
  },
  setPaused(memberId: string, paused: boolean, current: NotificationSettings): Promise<NotificationSettings> {
    return enqueueWrite(async (session) => {
      let target: NotificationSettings;
      if (paused) {
        // 서버 요청 전에 보관해 응답 유실·화면 종료 뒤에도 이전 선택을 복원한다.
        const previous = await readPauseSettings(memberId);
        if (!previous) await AsyncStorage.setItem(pauseKey(memberId), JSON.stringify(current));
        target = { pushEnabled: false, proactiveEnabled: false };
      } else {
        const previous = await readPauseSettings(memberId);
        if (!previous) throw new ApiError('INVALID_REQUEST', '이전 알림 설정을 확인하지 못했습니다. 알림 설정을 다시 선택해주세요.');
        target = previous;
      }
      if (getSessionVersion() !== session) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
      const updated = parseSettings(await apiRequest('/members/me/notification-settings', { method: 'PATCH', json: target }));
      if (!paused) await AsyncStorage.removeItem(pauseKey(memberId));
      return updated;
    });
  },
};
