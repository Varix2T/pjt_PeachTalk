import { ApiError, requestUrl } from './apiClient';
import { getAccessToken } from './apiConfig';
import { id } from './apiValidation';
import { characterService } from './characterService';

// JSON API를 먼저 호출해 만료된 Access Token의 재발급을 거친 후 재생 헤더를 만든다.
// 토큰을 S3나 외부 URL로 보내지 않고 앱과 같은 API 서버로만 보낸다.
export async function getBgmSource(characterId: string, signal?: AbortSignal) {
  const validId = id(characterId);
  const character = await characterService.getCharacterById(validId);
  if (signal?.aborted) throw new ApiError('REQUEST_CANCELLED', '요청이 취소되었습니다.');
  if (!character?.bgmAvailable) throw new ApiError('NOT_FOUND', '등록된 배경음악이 없습니다.');
  const token = getAccessToken();
  if (!token) throw new ApiError('UNAUTHORIZED', '다시 로그인해주세요.', 401);
  return { uri: requestUrl(`/characters/${validId}/bgm`), headers: { Authorization: `Bearer ${token}` } };
}
