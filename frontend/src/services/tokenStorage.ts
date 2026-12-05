import { Platform } from 'react-native';
import * as SecureStore from 'expo-secure-store';

// 자동 로그인용 Refresh Token 보관소. 기기의 암호화 저장소(Android Keystore·iOS Keychain)를 쓴다.
// 웹은 SecureStore가 없어 저장하지 않는다 (웹에서는 매번 로그인).
const REFRESH_TOKEN_KEY = 'peachtalk.refreshToken';
const supported = Platform.OS === 'android' || Platform.OS === 'ios';

// 저장·삭제를 요청 순서대로 처리한다. 순서가 뒤바뀌면 로그아웃 뒤에 옛 토큰이 다시 저장될 수 있다.
let queue: Promise<void> = Promise.resolve();

export function saveRefreshToken(token: string | null): Promise<void> {
  if (!supported) return Promise.resolve();
  queue = queue
    .then(() => token ? SecureStore.setItemAsync(REFRESH_TOKEN_KEY, token) : SecureStore.deleteItemAsync(REFRESH_TOKEN_KEY))
    .catch(() => {}); // 저장 실패는 자동 로그인만 안 될 뿐 현재 세션에는 영향이 없다.
  return queue;
}

export async function loadRefreshToken(): Promise<string | null> {
  if (!supported) return null;
  await queue;
  try {
    const token = await SecureStore.getItemAsync(REFRESH_TOKEN_KEY);
    return token?.trim() ? token : null;
  } catch {
    return null;
  }
}
