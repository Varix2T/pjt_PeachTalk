import { Text } from './AppText';
import React, { useEffect, useRef } from 'react';
import { Animated, StyleSheet, TouchableOpacity } from 'react-native';
import { colors } from '../../theme/colors';
import { Icon } from './Icon';

export interface NoticeAction {
  label: string;
  onPress: () => void;
}

/** 모달 없이 위에서 내려오는 안내. 반복 요청은 시간을 연장하지 않는다. */
export const SlideDownNotice: React.FC<{
  visible: boolean; message: string; onHidden: () => void;
  kind?: 'info' | 'success' | 'error';
  action?: NoticeAction;
  topOffset?: number;
}> = ({ visible, message, onHidden, kind = 'info', action, topOffset = 8 }) => {
  const progress = useRef(new Animated.Value(0)).current;
  const hiddenCallback = useRef(onHidden);
  hiddenCallback.current = onHidden;
  useEffect(() => {
    if (!visible) return;
    let active = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const enter = Animated.timing(progress, { toValue: 1, duration: 180, useNativeDriver: true });
    enter.start(({ finished }) => {
      if (!finished || !active) return;
      timer = setTimeout(() => {
        Animated.timing(progress, { toValue: 0, duration: 180, useNativeDriver: true })
          .start(({ finished: exited }) => { if (active && exited) hiddenCallback.current(); });
      }, action ? 5000 : 3000);
    });
    return () => {
      active = false;
      if (timer) clearTimeout(timer);
      progress.stopAnimation();
      progress.setValue(0);
    };
  }, [visible, progress, action]);
  if (!visible) return null;
  return (
    <Animated.View pointerEvents={action ? 'box-none' : 'none'} style={[styles.notice, {
      top: topOffset,
      opacity: progress,
      transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [-80, 0] }) }],
    }]}>
      <Icon name={kind === 'success' ? 'check' : 'alert'} size={22} color={colors.noticeText} strokeWidth={2} />
      <Text style={styles.text} accessibilityRole="alert" accessibilityLiveRegion="polite">{message}</Text>
      {action && <TouchableOpacity style={styles.action} activeOpacity={0.7}
        accessibilityRole="button" accessibilityLabel={action.label}
        onPress={() => { hiddenCallback.current(); action.onPress(); }}>
        <Text style={styles.actionText}>{action.label}</Text>
      </TouchableOpacity>}
    </Animated.View>
  );
};

const styles = StyleSheet.create({
  notice: { position: 'absolute', left: 16, right: 16, zIndex: 100,
    elevation: 12, borderRadius: 12, paddingHorizontal: 18, paddingVertical: 12,
    minHeight: 56, flexDirection: 'row', alignItems: 'center', gap: 12,
    backgroundColor: colors.noticeBackground, borderWidth: StyleSheet.hairlineWidth, borderColor: colors.borderLight },
  text: { flex: 1, color: colors.noticeText, fontSize: 15, lineHeight: 22, fontWeight: '600' },
  action: { minHeight: 44, justifyContent: 'center', paddingLeft: 4 },
  actionText: { color: colors.noticeText, fontSize: 14, lineHeight: 20, fontWeight: '600' },
});
