import { useMemo, useSyncExternalStore } from 'react';
import { getAccessToken, subscribeAccessToken } from '../services/apiConfig';
import { authImageSource, type RemoteImageSource } from '../services/authImage';

// 원격 이미지 주소를 expo-image <Image source> 값으로 바꾼다. 우리 서버 이미지면 로그인 토큰을 붙인다 (S15P31C109-319)
// 토큰이 재발급되면 새 토큰으로 다시 만들어진다 → 화면에 오래 머물러도 만료된 토큰으로 요청하지 않는다
// 주소가 없으면 undefined (기본 이미지를 보여 줄 자리)
//
// 헤더가 붙는 이미지는 react-native Image가 아니라 expo-image로 그린다.
// Expo Go Android의 react-native Image는 source에 headers를 넣어도 실제 요청에 싣지 않아 401이 났다 (2026-11-09 로컬 접속 기록으로 확인)
export function useAuthImageSource(uri?: string | null): RemoteImageSource | undefined {
  const token = useSyncExternalStore(subscribeAccessToken, getAccessToken, getAccessToken);
  // 주소·토큰이 같으면 같은 객체를 돌려줘 이미지를 다시 받지 않게 한다
  return useMemo(() => (uri ? authImageSource(uri, token) : undefined), [uri, token]);
}
