import type { Photocard } from '../types/photocard';
import { apiRequest } from './apiClient';
import { id, invalidResponse, record, string } from './apiValidation';

// 포토카드 한 장의 응답을 확인해 앱 타입으로 바꾼다 (사진첩 조회, 메시지 전송 응답이 같이 쓴다)
export function parsePhotocard(value: unknown): Photocard {
  const data = record(value);
  const imageUrl = string(data.imageUrl);
  if (!/^https?:\/\//i.test(imageUrl) || !string(data.gradeCode).trim() || !string(data.gradeName).trim()) {
    return invalidResponse();
  }
  return {
    id: id(data.id),
    characterId: id(data.characterId),
    gradeCode: string(data.gradeCode),
    gradeName: string(data.gradeName),
    imageUrl,
    acquiredAt: string(data.acquiredAt),
  };
}

export const photocardService = {
  // 내 사진첩 (GET /api/photocards/me, S15P31C109-380). 최근에 얻은 카드가 먼저 온다
  async getMyPhotocards(signal?: AbortSignal): Promise<Photocard[]> {
    const data = await apiRequest<unknown>('/photocards/me', { signal });
    return Array.isArray(data) ? data.map(parsePhotocard) : invalidResponse();
  },
};
