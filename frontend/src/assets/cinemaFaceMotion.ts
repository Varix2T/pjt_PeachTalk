import type { ImageSourcePropType } from 'react-native';
export type FaceRegion = readonly [cx: number, cy: number, rx: number, ry: number];
export interface CinemaFaceMotionPreset {
  base: ImageSourcePropType;
  browPatches?: Partial<Record<'shy' | 'worried', { source: ImageSourcePropType; rect: readonly [number, number, number, number]; region: FaceRegion; rotation?: number }>>;
  cleanBase?: boolean;
  eyeFeather?: number;
  silhouette?: ImageSourcePropType;
  openEyes?: ImageSourcePropType;
  shyFace?: ImageSourcePropType;
  cheeks?: readonly FaceRegion[];
  shyBrows?: readonly FaceRegion[];
  worriedBrows?: readonly FaceRegion[];
  shyMouth?: readonly FaceRegion[];
  shyMouthImage?: ImageSourcePropType;
  shyMouthBackground?: ImageSourcePropType;
  blink: readonly ImageSourcePropType[];
  surprise: ImageSourcePropType;
  mouths: { calm: ImageSourcePropType; smile: ImageSourcePropType; sad: ImageSourcePropType; oh: ImageSourcePropType; shy?: ImageSourcePropType };
  brows: { neutral: ImageSourcePropType; shy: ImageSourcePropType; worried: ImageSourcePropType };
  regions: { eyes: readonly FaceRegion[]; brows: readonly FaceRegion[]; mouth: readonly FaceRegion[] };
}
const niaBase = require('../../assets/cinema/nia-cinema-face-clean-v5-neutral.png');
const niaSurprise = require('../../assets/cinema/nia-face-motion-v1/nia-expression-surprised-v2.png');
const ayaBase = require('../../assets/cinema/face-polish-v3/aya-soft-base-v3.png');
const ayaSoft = require('../../assets/cinema/aya-soft-face-v2/aya-soft-base.png');
const ayaSurprise = require('../../assets/cinema/aya-soft-face-v2/aya-soft-surprise.png');
const komiBase = require('../../assets/cinema/komi-relaxed-pose-v3/komi-base.png');
const komiSurprise = require('../../assets/cinema/komi-face-motion-v1/komi-surprise.png');
const presets: Record<string, CinemaFaceMotionPreset> = {
  niah: {
    browPatches: {
      shy: { source: require('../../assets/cinema/nia-brow-extension-v1/shy-crop.png'), rect: [355,270,165,92], region: [435,320,90,16], rotation: -17 },
      worried: { source: require('../../assets/cinema/nia-brow-extension-v1/worried-crop.png'), rect: [355,270,165,92], region: [435,320,90,16], rotation: -17 },
    },
    worriedBrows: [[438,312,73,36],[620,289,72,32]],
    shyBrows: [[438,312,73,36],[620,289,72,32]],
    shyFace: require('../../assets/cinema/shy-face-v2/nia-shy.png'), cheeks: [[437,442,55,26],[645,416,53,26]],
    base: niaBase, surprise: niaSurprise,
    blink: [
      require('../../assets/cinema/nia-face-motion-v1/nia-neutral-quarter.png'),
      require('../../assets/cinema/nia-face-motion-v1/nia-neutral-half.png'),
      require('../../assets/cinema/nia-face-motion-v1/nia-neutral-threequarter.png'),
      require('../../assets/cinema/nia-face-motion-v1/nia-neutral-closed.png'),
    ],
    mouths: { calm: require('../../assets/cinema/nia-face-motion-v1/nia-mouth-calm.png'), smile: niaBase, sad: require('../../assets/cinema/nia-cinema-face-clean-v5-worried.png'), oh: niaSurprise },
    brows: { neutral: niaBase, shy: require('../../assets/cinema/nia-cinema-face-clean-v5-shy.png'), worried: require('../../assets/cinema/face-polish-v3/nia-worried-brows-v3.png') },
    regions: { eyes: [[435.2,387.1,71.68,43],[622.6,359.4,71.68,43]], brows: [[438,312,70,34],[620,289,72,32]], mouth: [[540,480,65,30]] },
  },
  ayaa: {
    shyMouthImage: require('../../assets/cinema/aya-mouth-tone-v4/aya-shy-mouth-v4.png'),
    shyMouthBackground: require('../../assets/cinema/aya-soft-face-v2/aya-soft-smile.png'),
    shyFace: require('../../assets/cinema/shy-face-v2/aya-shy.png'), cheeks: [[455,433,60,28],[690,413,58,28]],
    base: ayaBase, openEyes: ayaBase, surprise: ayaSurprise,
    blink: [
      require('../../assets/cinema/aya-soft-face-v2/aya-soft-quarter.png'),
      require('../../assets/cinema/aya-soft-face-v2/aya-soft-half.png'),
      require('../../assets/cinema/aya-soft-face-v2/aya-soft-threequarter.png'),
      require('../../assets/cinema/aya-soft-face-v2/aya-soft-closed.png'),
    ],
    mouths: { calm: ayaSoft, smile: require('../../assets/cinema/aya-soft-face-v2/aya-soft-smile.png'), sad: require('../../assets/cinema/aya-soft-face-v2/aya-soft-sad.png'), oh: ayaSurprise },
    brows: { neutral: ayaBase, shy: ayaSoft, worried: require('../../assets/cinema/aya-soft-face-v2/aya-soft-worried-brows.png') },
    regions: { eyes: [[485,375,100,58],[651,354,100,58]], brows: [[475,318,68,26],[651,298,68,26]], mouth: [[576,478,62,30]] },
  },
  komi: {
    shyMouthImage: require('../../assets/cinema/face-polish-v6/komi-shy-mouth-v6.png'),
    shyMouth: [[581,539,58,17]],
    shyFace: require('../../assets/cinema/face-polish-v5/komi-shy-v5.png'), cheeks: [[465,477,62,30],[724,495,58,30]],
    base: komiBase, openEyes: komiBase, surprise: komiSurprise,
    blink: [
      require('../../assets/cinema/komi-face-motion-v1/komi-quarter.png'),
      require('../../assets/cinema/komi-face-motion-v1/komi-half.png'),
      require('../../assets/cinema/komi-face-motion-v1/komi-threequarter.png'),
      require('../../assets/cinema/komi-face-motion-v1/komi-closed.png'),
    ],
    mouths: { calm: require('../../assets/cinema/komi-face-motion-v1/komi-calm.png'), smile: require('../../assets/cinema/komi-face-motion-v1/komi-smile.png'), sad: require('../../assets/cinema/komi-face-motion-v1/komi-sad.png'), oh: komiSurprise },
    brows: { neutral: komiBase, shy: require('../../assets/cinema/komi-cinema-face-clean-v5-shy.png'), worried: require('../../assets/cinema/komi-cinema-face-clean-v5-worried.png') },
    regions: { eyes: [[495,397,76,47],[697,422,76,47]], brows: [[500,311,76,33],[716,336,76,33]], mouth: [[581,545,82,48]] },
  },
};
export function getCinemaFaceMotion(characterId: string): CinemaFaceMotionPreset | undefined {
  return Object.prototype.hasOwnProperty.call(presets, characterId) ? presets[characterId] : undefined;
}
