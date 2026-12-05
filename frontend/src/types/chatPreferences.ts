export type ChatTextSize = '작게' | '보통' | '크게';

export interface ChatPreferences {
  textSize: ChatTextSize;
  enterToSend: boolean;
}

export const DEFAULT_CHAT_PREFERENCES: ChatPreferences = {
  textSize: '보통',
  enterToSend: false,
};

export const CHAT_TEXT_SCALE: Record<ChatTextSize, number> = {
  작게: 0.9,
  보통: 1,
  크게: 1.2,
};
