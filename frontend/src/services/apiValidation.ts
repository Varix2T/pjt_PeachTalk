import { ApiError } from './apiClient';

export const invalidResponse = (): never => { throw new ApiError('INVALID_RESPONSE', '서버 응답 형식을 확인하지 못했습니다.'); };
export const record = (value: unknown): Record<string, unknown> =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : invalidResponse();
export const string = (value: unknown): string => typeof value === 'string' ? value : invalidResponse();
export const id = (value: unknown): string => {
  if (typeof value === 'string' && /^[1-9]\d*$/.test(value)) return value;
  if (typeof value === 'number' && Number.isSafeInteger(value) && value > 0) return String(value);
  return invalidResponse();
};
export const cursor = (value: unknown): string | null => value === null ? null : id(value);
export const imageUrl = (value: unknown): string | null => {
  if (value == null || value === '') return null;
  const text = string(value);
  return /^https?:\/\//i.test(text) ? text : invalidResponse();
};
