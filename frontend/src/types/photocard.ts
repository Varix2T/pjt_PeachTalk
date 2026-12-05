import type { CharacterId } from './character';

// 회원이 얻은 포토카드 한 장 (S15P31C109-380·382)
// 사진첩 조회(GET /api/photocards/me)와 메시지 전송 응답의 acquiredPhotocard가 같은 모양이다
export interface Photocard {
  id: string;
  characterId: CharacterId;
  // LEGENDARY / RARE / COMMON. 등급은 서버 DB에서 관리하므로 모르는 값이 올 수 있다
  gradeCode: string;
  // 화면에 보여 줄 등급 이름 (전설·희귀·일반)
  gradeName: string;
  // 이미지 조회 API 주소. 로그인 토큰을 붙여야 열린다 (useAuthImageSource)
  imageUrl: string;
  acquiredAt: string;
}
