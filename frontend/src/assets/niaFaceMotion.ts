/** Shared blink; surprise adds a small open mouth and subtly smaller irises. */
export const NIA_FACE_MOODS = ['neutral', 'happy', 'shy', 'worried', 'surprised'] as const;
export type NiaFaceMood = typeof NIA_FACE_MOODS[number];
export const NIA_BLINK_DURATION_MS = 200;
export const NIA_BLINK_THRESHOLDS = [0.08, 0.16, 0.24, 0.64, 0.76, 0.88, 1] as const;
const BLINK_FRAMES = [1, 2, 3, 4, 3, 2, 1] as const;
export function niaBlinkFrame(elapsedMs: number, durationMs = NIA_BLINK_DURATION_MS): number {
  if (!Number.isFinite(elapsedMs) || !Number.isFinite(durationMs) || durationMs <= 0 || elapsedMs < 0 || elapsedMs >= durationMs) return 0;
  const progress = elapsedMs / durationMs;
  return BLINK_FRAMES[NIA_BLINK_THRESHOLDS.findIndex((threshold) => progress < threshold)] ?? 0;
}
export const NIA_MOUTH_BY_MOOD = {
  neutral: 'calm', happy: 'smile', shy: 'smile', worried: 'sad', surprised: 'oh',
} as const;
export const NIA_BROWS_BY_MOOD = {
  neutral: 'neutral', happy: 'neutral', shy: 'shy', worried: 'worried', surprised: 'neutral',
} as const;
export function niaFaceMood(expression: number): NiaFaceMood {
  return NIA_FACE_MOODS[Number.isFinite(expression) ? Math.max(0, Math.min(4, Math.floor(expression))) : 0];
}
