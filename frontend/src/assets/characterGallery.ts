import type { ImageSourcePropType } from 'react-native';
import type { CharacterId } from '../types/character';

export interface CharacterGalleryPhoto {
  id: string;
  source: ImageSourcePropType;
}

// API 연결 필수 — 서버 갤러리 사진이 없을 때 사용하는 소개 페이지 목업 사진이다.
// 캐릭터 API의 code로 선택하며, 서버 galleryImages가 있으면 화면에서 서버 사진을 우선한다.
const mockCharacterGalleries: Partial<Record<CharacterId, CharacterGalleryPhoto[]>> = {
  ayaa: [
    { id: 'profile', source: require('../../assets/characters/gallery/ayaa/profile.png') },
    { id: 'stage', source: require('../../assets/characters/gallery/ayaa/stage.png') },
    { id: 'cafe', source: require('../../assets/characters/gallery/ayaa/cafe.png') },
  ],
  komi: [
    { id: 'profile', source: require('../../assets/characters/gallery/komi/profile.png') },
    { id: 'stage', source: require('../../assets/characters/gallery/komi/stage.png') },
    { id: 'cafe', source: require('../../assets/characters/gallery/komi/cafe.png') },
  ],
  niah: [
    { id: 'profile', source: require('../../assets/characters/gallery/niah/profile.png') },
    { id: 'stage', source: require('../../assets/characters/gallery/niah/stage.png') },
    { id: 'cafe', source: require('../../assets/characters/gallery/niah/cafe.png') },
  ],
};

export function getCharacterGallery(characterId: CharacterId): CharacterGalleryPhoto[] {
  const photos = Object.prototype.hasOwnProperty.call(mockCharacterGalleries, characterId) ? mockCharacterGalleries[characterId] : undefined;
  return photos?.map(photo => ({ ...photo })) || [];
}
