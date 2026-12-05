import { useCallback, useRef, useState } from 'react';
import { useFocusEffect } from '@react-navigation/native';
import { getSessionVersion } from '../services/apiConfig';
import { notificationSettingsService, type NotificationSettings } from '../services/notificationSettingsService';
import { showNotice } from './noticeStore';

export function useNotificationSettings(memberId: string) {
  const [state, setState] = useState<{ memberId: string; settings: NotificationSettings | null; paused: boolean }>({
    memberId, settings: null, paused: false,
  });
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const active = useRef(false);
  const saveInProgress = useRef(false);
  const currentMember = useRef(memberId);
  currentMember.current = memberId;
  const settings = state.memberId === memberId ? state.settings : null;
  const paused = state.memberId === memberId && state.paused;

  useFocusEffect(useCallback(() => {
    let current = true;
    active.current = true;
    setLoading(true);
    setSaving(saveInProgress.current);
    setError(null);
    notificationSettingsService.getState(memberId)
      .then(value => { if (current) setState({ memberId, ...value }); })
      .catch(failure => { if (current) setError(failure instanceof Error ? failure.message : '알림 설정을 불러오지 못했습니다.'); })
      .finally(() => {
        if (current) {
          setLoading(false);
          setSaving(saveInProgress.current);
        }
      });
    return () => { current = false; active.current = false; };
  }, [memberId, reload]));

  const saveSettings = async (write: () => Promise<NotificationSettings>, nextPaused: boolean) => {
    if (!active.current || loading || error || !settings || saveInProgress.current) return;
    const session = getSessionVersion();
    const isCurrent = () => active.current && currentMember.current === memberId && getSessionVersion() === session;
    saveInProgress.current = true;
    setSaving(true);
    try {
      const updated = await write();
      if (isCurrent()) setState({ memberId, settings: updated, paused: nextPaused });
    } catch (failure) {
      if (isCurrent()) {
        showNotice(failure instanceof Error ? failure.message : '알림 설정을 저장하지 못했습니다.', { kind: 'error' });
        setReload(value => value + 1);
      }
    } finally {
      saveInProgress.current = false;
      if (isCurrent()) setSaving(false);
    }
  };

  return {
    settings, paused, loading: loading || state.memberId !== memberId, error,
    ready: !!settings && !loading && !saving && !error,
    updateSettings: (patch: Partial<NotificationSettings>) => {
      if (paused) return Promise.resolve();
      return saveSettings(() => notificationSettingsService.updateSettings(patch), false);
    },
    setPaused: (nextPaused: boolean) => {
      if (!settings || nextPaused === paused) return Promise.resolve();
      return saveSettings(() => notificationSettingsService.setPaused(memberId, nextPaused, settings), nextPaused);
    },
    retry: () => setReload(value => value + 1),
  };
}
