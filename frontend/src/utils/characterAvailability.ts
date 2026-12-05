import { ApiError } from '../services/apiClient';

// 관리자가 숨긴 캐릭터(S15P31C109-404·405)의 프로필·소개를 열었을 때 보여 주는 안내
export const CHARACTER_UNAVAILABLE_NOTICE = '지금은 볼 수 없는 캐릭터예요';

// 캐릭터 상세가 404면 숨겨졌거나 없어진 캐릭터다 (숨긴 캐릭터는 서버가 404로 답한다)
export const isCharacterUnavailable = (failure: unknown): boolean =>
  failure instanceof ApiError && failure.status === 404;
