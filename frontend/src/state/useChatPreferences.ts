import { useEffect, useRef, useState } from 'react';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { DEFAULT_CHAT_PREFERENCES, type ChatPreferences } from '../types/chatPreferences';
import { showNotice } from './noticeStore';

const storageKey = (memberId: string) => `chat-preferences-${memberId}`;

export function useChatPreferences(memberId: string) {
  const [state, setState] = useState({ memberId, preferences: DEFAULT_CHAT_PREFERENCES, ready: !memberId });
  const current = useRef(state);
  const writes = useRef(Promise.resolve());

  useEffect(() => {
    let active = true;
    const initial = { memberId, preferences: DEFAULT_CHAT_PREFERENCES, ready: !memberId };
    current.current = initial;
    setState(initial);
    if (!memberId) return;

    writes.current
      .then(() => AsyncStorage.getItem(storageKey(memberId)))
      .then((raw): ChatPreferences => {
        const saved = raw ? JSON.parse(raw) : null;
        return {
          textSize: ['작게', '보통', '크게'].includes(saved?.textSize) ? saved.textSize : '보통',
          enterToSend: saved?.enterToSend === true,
        };
      })
      .catch(() => DEFAULT_CHAT_PREFERENCES)
      .then((preferences) => {
        if (!active) return;
        const restored = { memberId, preferences, ready: true };
        current.current = restored;
        setState(restored);
      });

    return () => { active = false; };
  }, [memberId]);

  const updatePreferences = (patch: Partial<ChatPreferences>) => {
    const previous = current.current;
    if (!memberId || previous.memberId !== memberId || !previous.ready) return;
    const next = { ...previous, preferences: { ...previous.preferences, ...patch } };
    current.current = next;
    setState(next);
    // 빠르게 바꾼 설정도 마지막 선택 순서대로 저장한다.
    writes.current = writes.current
      .then(() => AsyncStorage.setItem(storageKey(memberId), JSON.stringify(next.preferences)))
      .catch(() => {
        if (current.current.memberId === memberId) {
          showNotice('채팅 설정을 기기에 저장하지 못했어요. 다시 설정해주세요.', { kind: 'error' });
        }
      });
  };

  return {
    preferences: state.memberId === memberId ? state.preferences : DEFAULT_CHAT_PREFERENCES,
    ready: state.memberId === memberId && state.ready,
    updatePreferences,
  };
}
