import type { NoticeAction } from '../components/common/SlideDownNotice';

export interface NoticeOptions {
  kind?: 'info' | 'success' | 'error';
  action?: NoticeAction;
}

export interface AppNotice extends NoticeOptions {
  id: number;
  message: string;
}

let sequence = 0;
let current: AppNotice | null = null;
const listeners = new Set<() => void>();

export function showNotice(message: string, options: NoticeOptions = {}): void {
  if (!message.trim()) return;
  const kind = options.kind ?? 'info';
  // 같은 안내를 연속으로 눌러도 표시 시간을 계속 늘리지 않는다.
  if (current?.message === message && current.kind === kind && current.action === options.action) return;
  current = { id: ++sequence, message, kind, action: options.action };
  listeners.forEach(listener => listener());
}

export function dismissNotice(id: number): void {
  // 이전 알림의 타이머가 새로 표시한 알림을 닫지 못하게 한다.
  if (current?.id !== id) return;
  current = null;
  listeners.forEach(listener => listener());
}

export const getNotice = () => current;
export const subscribeNotice = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};
