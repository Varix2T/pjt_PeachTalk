import type { ImageSourcePropType } from 'react-native';
import type { CharacterId } from '../types/character';

// API 연결 시 삭제 필요: 시작 — 서버에서 받은 대표·미니 이미지 URL로 교체한다.
export const characterImages: Partial<Record<CharacterId, ImageSourcePropType>> = {
  ayaa: require('../../assets/characters/ayaa-soft-profile-v2.png'),
  komi: require('../../assets/characters/komi.png'),
  niah: require('../../assets/characters/niah.png'),
};

export const characterMiniImages: Partial<Record<CharacterId, ImageSourcePropType>> = {
  ayaa: require('../../assets/characters/ayaa-mini.png'),
  komi: require('../../assets/characters/komi-mini.png'),
  niah: require('../../assets/characters/niah-mini.png'),
};
// API 연결 시 삭제 필요: 끝

// Local profile framing only; keep the card position and other portraits unchanged.
export const characterProfileImageScales: Partial<Record<CharacterId, number>> = {
  ayaa: 1,
};
