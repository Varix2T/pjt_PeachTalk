import React, { useSyncExternalStore } from 'react';
import { StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { dismissNotice, getNotice, subscribeNotice } from '../../state/noticeStore';
import { SlideDownNotice } from './SlideDownNotice';

/** 화면 이동이나 로그아웃 뒤에도 안내를 표시하는 앱 공통 영역. */
export function NoticeHost() {
  const notice = useSyncExternalStore(subscribeNotice, getNotice, getNotice);
  const insets = useSafeAreaInsets();
  if (!notice) return null;

  return (
    <View pointerEvents="box-none" style={styles.overlay}>
      <SlideDownNotice key={notice.id} visible message={notice.message} kind={notice.kind}
        action={notice.action} topOffset={insets.top + 8} onHidden={() => dismissNotice(notice.id)} />
    </View>
  );
}

const styles = StyleSheet.create({
  overlay: { ...StyleSheet.absoluteFill, zIndex: 1000, elevation: 20 },
});
