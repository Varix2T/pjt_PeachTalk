import type { ImageSourcePropType } from 'react-native';
import type { CharacterId } from '../types/character';

export const CINEMA_EXPRESSION_KEYS = ['neutral', 'happy', 'shy', 'worried', 'surprised'] as const;
export const CINEMA_EXPRESSIONS = ['기본', '기쁨', '부끄러움', '걱정', '놀람'] as const;
export type CinemaExpression = typeof CINEMA_EXPRESSION_KEYS[number];

export interface CinemaPresentation {
  backgroundColor: string;
  roomBackground?: ImageSourcePropType;
  accentColor: string;
  portraits: Record<CinemaExpression, ImageSourcePropType>;
  motion: { rise: number; zoom: number; upMs: number; downMs: number; nodDegrees: number };
}

// Local prototype assets and presentation presets. Production assets/palette can
// later be supplied by character configuration without changing the renderer.
export const CINEMA_CHARACTERS: Partial<Record<CharacterId, CinemaPresentation>> = {
  ayaa: {
    roomBackground: require('../../assets/cinema/bg-aya-v1.png'),
    backgroundColor: '#BCAEE1', accentColor: '#76549F',
    portraits: {
      neutral: require('../../assets/cinema/aya-cinema-face-clean-v5-neutral.png'),
      happy: require('../../assets/cinema/aya-cinema-face-clean-v5-happy.png'),
      shy: require('../../assets/cinema/aya-cinema-face-clean-v5-shy.png'),
      worried: require('../../assets/cinema/aya-cinema-face-clean-v5-worried.png'),
      surprised: require('../../assets/cinema/aya-cinema-face-clean-v5-surprised.png'),
    },
    motion: { rise: 0.4, zoom: 0, upMs: 2800, downMs: 3200, nodDegrees: 0 },
  },
  komi: {
    roomBackground: require('../../assets/cinema/bg-komi-v1.png'),
    backgroundColor: '#F6C6D9', accentColor: '#A83F70',
    portraits: {
      neutral: require('../../assets/cinema/komi-cinema-face-clean-v5-neutral.png'),
      happy: require('../../assets/cinema/komi-cinema-face-clean-v5-happy.png'),
      shy: require('../../assets/cinema/komi-cinema-face-clean-v5-shy.png'),
      worried: require('../../assets/cinema/komi-cinema-face-clean-v5-worried.png'),
      surprised: require('../../assets/cinema/komi-cinema-face-clean-v5-surprised.png'),
    },
    motion: { rise: 0.4, zoom: 0, upMs: 2300, downMs: 2700, nodDegrees: 0 },
  },
  niah: {
    roomBackground: require('../../assets/cinema/bg-nia-v1.png'),
    backgroundColor: '#C4E5DC', accentColor: '#287761',
    portraits: {
      neutral: require('../../assets/cinema/nia-cinema-face-clean-v5-neutral.png'),
      happy: require('../../assets/cinema/nia-cinema-face-clean-v5-happy.png'),
      shy: require('../../assets/cinema/nia-cinema-face-clean-v5-shy.png'),
      worried: require('../../assets/cinema/nia-cinema-face-clean-v5-worried.png'),
      surprised: require('../../assets/cinema/nia-cinema-face-clean-v5-surprised.png'),
    },
    motion: { rise: 0.4, zoom: 0, upMs: 3100, downMs: 3500, nodDegrees: 0 },
  },
};

export function getCinemaPresentation(characterId: CharacterId): CinemaPresentation | undefined {
  return Object.prototype.hasOwnProperty.call(CINEMA_CHARACTERS, characterId) ? CINEMA_CHARACTERS[characterId] : undefined;
}
