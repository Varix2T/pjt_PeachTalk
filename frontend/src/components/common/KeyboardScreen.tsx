import React from 'react';
import { KeyboardAvoidingView, Platform, StyleSheet, type KeyboardAvoidingViewProps } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

/** 입력 화면에서 공유하는 키보드 회피. 화면 또는 Modal 내부에 하나만 둔다.
 * 폼은 ScrollView, 채팅은 FlatList를 자식으로 두어 남은 영역에서 스크롤한다.
 * 기본 offset은 바깥 SafeAreaView의 상단 여백. 별도 배치는 명시적으로 조정한다.
 */
export const KeyboardScreen: React.FC<Omit<KeyboardAvoidingViewProps, 'behavior'>> = ({
  children, style, keyboardVerticalOffset, ...props
}) => {
  const insets = useSafeAreaInsets();
  return (
    <KeyboardAvoidingView
      {...props}
      style={[styles.container, style]}
      behavior={Platform.OS === 'ios' ? 'padding' : Platform.OS === 'android' ? 'height' : undefined}
      keyboardVerticalOffset={keyboardVerticalOffset ?? (Platform.OS === 'web' ? 0 : insets.top)}
    >
      {children}
    </KeyboardAvoidingView>
  );
};

const styles = StyleSheet.create({ container: { flex: 1 } });
