import React, { useEffect, useRef, useState } from 'react';
import { useIsFocused } from '@react-navigation/native';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { type GestureResponderEvent, StyleSheet, Switch, View } from 'react-native';
import { useAudioPlayer, useAudioPlayerStatus } from 'expo-audio';
import { colors } from '../../theme/colors';
import type { CharacterId } from '../../types/character';
import { Text } from '../common/AppText';
import { PopupMenu } from '../common/PopupMenu';
import { getBgmSource } from '../../services/bgmService';
import { getDevelopmentBgmSource } from '../../assets/developmentBgm';
import { ApiError } from '../../services/apiClient';
import { showNotice } from '../../state/noticeStore';

export function useSavedVolume(key: string, defaultVolume: number) {
  const [volume, setVolume] = useState<number | null>(null);

  useEffect(() => {
    let active = true;
    AsyncStorage.getItem(key).then((saved) => {
      if (!active) return;
      const value = saved === null ? defaultVolume : Number(saved);
      setVolume(Number.isInteger(value) && value >= 0 && value <= 100 ? value : defaultVolume);
    }).catch(() => {
      if (active) setVolume(defaultVolume);
    });
    return () => { active = false; };
  }, [key, defaultVolume]);

  function saveVolume(next: number) {
    setVolume(next);
    void AsyncStorage.setItem(key, String(next)).catch(() => {});
  }

  return { volume, saveVolume };
}

interface MenuProps {
  menuVisible: boolean;
  menuTop: number;
  onCloseMenu: () => void;
  onOpenRoomSettings: () => void;
  children?: React.ReactNode;
}

export function CinemaBgmButton({ characterId, characterCode, bgmAvailable, ...menu }: MenuProps & {
  characterId: CharacterId;
  characterCode?: string;
  bgmAvailable?: boolean;
}) {
  const isFocused = useIsFocused();
  if (!isFocused) return null;
  const localSource = getDevelopmentBgmSource(characterCode);
  if (!bgmAvailable && localSource === undefined) {
    return <PopupMenu visible={menu.menuVisible} top={menu.menuTop} onClose={menu.onCloseMenu}
      options={[{ key: 'settings', label: '채팅방 설정', icon: 'settings', onPress: menu.onOpenRoomSettings }]}>{menu.children}</PopupMenu>;
  }
  return <BgmToggle key={characterId} characterId={characterId} localSource={localSource} {...menu} />;
}

function BgmToggle({ characterId, localSource, menuVisible, menuTop, onCloseMenu, onOpenRoomSettings, children }: MenuProps & {
  characterId: CharacterId;
  localSource?: number;
}) {
  const player = useAudioPlayer(null);
  const { playing, isBuffering, error } = useAudioPlayerStatus(player);
  const bgm = useSavedVolume('cinema-bgm-volume', 60);
  const [loading, setLoading] = useState(false);
  const pending = useRef<AbortController | null>(null);

  useEffect(() => () => { pending.current?.abort(); }, []);
  useEffect(() => {
    if (error) showNotice('배경음악을 재생하지 못했어요. 다시 켜 주세요.', { kind: 'error' });
  }, [error]);

  async function setPlaying(enabled: boolean) {
    if (!enabled) {
      pending.current?.abort();
      player.pause();
      return;
    }
    if (bgm.volume === null || pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setLoading(true);
    try {
      const source = localSource ?? await getBgmSource(characterId, controller.signal);
      if (controller.signal.aborted) return;
      player.replace(source);
      player.volume = bgm.volume / 100;
      player.loop = true;
      player.play();
    } catch (failure) {
      if (!controller.signal.aborted && !(failure instanceof ApiError && failure.code === 'SESSION_CHANGED')) {
        showNotice(failure instanceof Error ? failure.message : '배경음악을 불러오지 못했어요.', { kind: 'error' });
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false);
      pending.current = null;
    }
  }

  const busy = loading || isBuffering;
  const ready = !busy && bgm.volume !== null;
  return (
    <PopupMenu visible={menuVisible} top={menuTop} onClose={onCloseMenu}
      options={[{ key: 'settings', label: '채팅방 설정', icon: 'settings', onPress: onOpenRoomSettings }]}>
      <View style={styles.settings}>
        <View style={styles.row}>
          <Text style={styles.label}>{busy ? '배경음악 불러오는 중' : '배경음악'}</Text>
          <Switch value={playing} disabled={!ready} onValueChange={setPlaying} accessibilityLabel="배경음악 켜기 또는 끄기" />
        </View>
        <VolumeSlider label="배경음악 음량" volume={bgm.volume} onChange={(next) => {
          player.volume = next / 100;
        }} onCommit={bgm.saveVolume} />
      </View>
      {children && <View style={styles.settings}>{children}</View>}
    </PopupMenu>
  );
}

const THUMB_SIZE = 20;

export function VolumeSlider({ label, volume, onChange, onCommit }: {
  label: string;
  volume: number | null;
  onChange: (value: number) => void;
  onCommit: (value: number) => void;
}) {
  const [width, setWidth] = useState(0);
  const [previewVolume, setPreviewVolume] = useState<number | null>(null);
  const pendingVolume = useRef<number | null>(null);
  const dragOrigin = useRef<{ pageX: number; offset: number } | null>(null);
  const trackWidth = Math.max(0, width - THUMB_SIZE);
  const thumbOffset = trackWidth * (previewVolume ?? volume ?? 0) / 100;
  const disabled = volume === null || trackWidth === 0;

  function previewOffset(offset: number) {
    const next = Math.min(1, Math.max(0, offset / trackWidth)) * 100;
    if (next === pendingVolume.current) return;
    pendingVolume.current = next;
    setPreviewVolume(next);
    onChange(next);
  }

  function startDrag({ nativeEvent: { locationX, pageX } }: GestureResponderEvent) {
    if (disabled) return;
    const touchOffset = locationX - THUMB_SIZE / 2;
    const onThumb = Math.abs(touchOffset - thumbOffset) <= THUMB_SIZE / 2;
    const offset = onThumb ? thumbOffset : touchOffset;
    // Use one screen-coordinate origin even when the finger moves over the thumb or track.
    dragOrigin.current = { pageX, offset };
    if (!onThumb) previewOffset(offset);
  }

  function moveDrag({ nativeEvent: { pageX } }: GestureResponderEvent) {
    const origin = dragOrigin.current;
    if (origin && !disabled) previewOffset(origin.offset + pageX - origin.pageX);
  }

  function commitVolume() {
    if (pendingVolume.current !== null) {
      const next = Math.round(pendingVolume.current);
      onChange(next);
      onCommit(next);
    }
    pendingVolume.current = null;
    dragOrigin.current = null;
    setPreviewVolume(null);
  }

  return (
    <View style={styles.volume}>
      <Text style={styles.volumeLabel}>{label}</Text>
      <View
        style={[styles.slider, disabled && styles.sliderDisabled]}
        onLayout={({ nativeEvent }) => setWidth(nativeEvent.layout.width)}
        onStartShouldSetResponder={() => !disabled}
        onResponderTerminationRequest={() => false}
        onResponderGrant={startDrag}
        onResponderMove={moveDrag}
        onResponderRelease={commitVolume}
        onResponderTerminate={commitVolume}
        accessible accessibilityRole="adjustable" accessibilityLabel={label}
        accessibilityState={{ disabled }}
        accessibilityValue={volume === null ? undefined : { min: 0, max: 100, now: volume }}
        accessibilityActions={[{ name: 'increment' }, { name: 'decrement' }]}
        onAccessibilityAction={({ nativeEvent }) => {
          if (volume === null || disabled) return;
          const next = nativeEvent.actionName === 'increment' ? Math.min(100, volume + 10) : Math.max(0, volume - 10);
          onChange(next);
          onCommit(next);
        }}
      >
        <View pointerEvents="none" style={styles.track}>
          <View style={[styles.fill, { width: thumbOffset }]} />
        </View>
        <View pointerEvents="none" style={[styles.thumb, { left: thumbOffset }]} />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  settings: { paddingHorizontal: 16, borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: colors.borderLight },
  row: { flexDirection: 'row', alignItems: 'center', minHeight: 48 },
  label: { flex: 1, color: colors.textPrimary, fontSize: 14 },
  volume: { paddingTop: 4, paddingBottom: 2 },
  volumeLabel: { color: colors.textPrimary, fontSize: 14 },
  slider: { height: 44, justifyContent: 'center' },
  sliderDisabled: { opacity: 0.45 },
  track: { height: 5, marginHorizontal: THUMB_SIZE / 2, borderRadius: 3, backgroundColor: colors.peachBorder },
  fill: { height: '100%', borderRadius: 3, backgroundColor: colors.peachPrimary },
  thumb: {
    position: 'absolute', top: (44 - THUMB_SIZE) / 2, width: THUMB_SIZE, height: THUMB_SIZE, borderRadius: THUMB_SIZE / 2,
    backgroundColor: colors.peachHover, borderWidth: 2, borderColor: colors.white,
    shadowColor: colors.peachHover, shadowOpacity: 0.24, shadowRadius: 3,
    shadowOffset: { width: 0, height: 1 }, elevation: 2,
  },
});
