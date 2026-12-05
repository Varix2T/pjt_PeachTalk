import React, { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, Easing, StyleSheet, View } from 'react-native';
import { colors } from '../../theme/colors';

export const ReplyPendingIndicator: React.FC<{ characterName: string; delayed?: boolean }> = ({ characterName, delayed = false }) => {
  const phase = useRef(new Animated.Value(0)).current;
  const [reduceMotion, setReduceMotion] = useState(true);
  useEffect(() => {
    let active = true;
    void AccessibilityInfo.isReduceMotionEnabled().then(value => { if (active) setReduceMotion(value); }).catch(() => {});
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', setReduceMotion);
    return () => { active = false; subscription.remove(); };
  }, []);
  useEffect(() => {
    phase.setValue(0);
    if (reduceMotion) return;
    const animation = Animated.loop(Animated.timing(phase, {
      toValue: 3, duration: 1500, easing: Easing.linear, useNativeDriver: true, isInteraction: false,
    }));
    animation.start();
    return () => animation.stop();
  }, [phase, reduceMotion]);
  const label = delayed ? '답장이 조금 늦어지고 있어요' : `${characterName} · 답장 준비 중`;
  return (
    <View style={styles.dots} accessible accessibilityLabel={label} accessibilityLiveRegion="polite">
      <View style={styles.dots} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
        {[0, 1, 2].map(index => {
          const peak = index + 0.5;
          const inputRange = [0, peak - 0.5, peak, peak + 0.5, 3].filter((value, i, values) => i === 0 || value !== values[i - 1]);
          const pulse = inputRange.map(value => value === peak ? 1 : 0);
          return <Animated.View key={index} style={[styles.dot, {
            opacity: reduceMotion ? 0.65 : phase.interpolate({ inputRange, outputRange: pulse.map(value => 0.3 + value * 0.7) }),
            transform: [{ scale: reduceMotion ? 1 : phase.interpolate({ inputRange, outputRange: pulse.map(value => 0.75 + value * 0.6) }) }],
          }]} />;
        })}
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  dots: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 7, minHeight: 24, minWidth: 34 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: colors.peachPrimary },
});
