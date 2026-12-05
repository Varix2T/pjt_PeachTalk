import React, { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, AppState, Easing, Image, StyleSheet, View } from 'react-native';
import { useIsFocused } from '@react-navigation/native';

import { SpriteFacePortrait } from './SpriteFacePortrait';
import { getCinemaFaceMotion } from '../../assets/cinemaFaceMotion';
import type { CharacterId } from '../../types/character';
import { getCinemaPresentation, CINEMA_EXPRESSION_KEYS, CINEMA_EXPRESSIONS, type CinemaPresentation } from '../../assets/cinemaCharacters';

/** Close conversation framing with a subtle whole-image idle, not a Live2D rig. */
interface PortraitProps { characterId: CharacterId; characterName: string; expression: number; reactionKey?: string; }
export function CinemaCharacterPortrait(props: PortraitProps) {
  const presentation = getCinemaPresentation(props.characterId);
  return presentation ? <AnimatedCinemaPortrait {...props} presentation={presentation} /> : null;
}

function AnimatedCinemaPortrait({ characterId, characterName, expression, presentation }: PortraitProps & { presentation: CinemaPresentation }) {
  const motion = presentation.motion;
  const [frame, setFrame] = useState({ width: 0, height: 0 });
  const [reduceMotion, setReduceMotion] = useState(true);
  const [active, setActive] = useState(AppState.currentState === 'active');
  const focused = useIsFocused();
  const breath = useRef(new Animated.Value(0)).current;
  // 바운스 효과 보류. 활성화 시 reactionKey를 위 매개변수에도 추가한다.
  // const nod = useRef(new Animated.Value(0)).current;
  // const lastReaction = useRef(reactionKey);

  useEffect(() => {
    let mounted = true;
    let receivedEvent = false;
    const motion = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      receivedEvent = true;
      setReduceMotion(value);
    });
    AccessibilityInfo.isReduceMotionEnabled().then((value) => {
      if (mounted && !receivedEvent) setReduceMotion(value);
    }).catch(() => { /* Keep motion off when the preference cannot be read. */ });
    const state = AppState.addEventListener('change', (value) => setActive(value === 'active'));
    return () => { mounted = false; motion.remove(); state.remove(); };
  }, []);

  useEffect(() => {
    if (reduceMotion || !active || !focused) { breath.setValue(0); return; }
    const idle = Animated.loop(Animated.sequence([
      Animated.timing(breath, { toValue: 1, duration: motion.upMs, easing: Easing.inOut(Easing.sin), useNativeDriver: true, isInteraction: false }),
      Animated.timing(breath, { toValue: 0, duration: motion.downMs, easing: Easing.inOut(Easing.sin), useNativeDriver: true, isInteraction: false }),
    ]));
    idle.start();
    return () => { idle.stop(); breath.setValue(0); };
  }, [active, focused, reduceMotion, breath, motion]);



  const index = Number.isFinite(expression) ? Math.max(0, Math.min(4, Math.floor(expression))) : 0;
  const source = presentation.portraits[CINEMA_EXPRESSION_KEYS[index]];
  const size = Image.resolveAssetSource(source);
  // 머리가 들어갈 높이를 확보하고 하단을 맞춘다. 긴 화면의 남는 공간은 위쪽에 둔다.
  const headroom = Math.min(12, frame.height * 0.02) + motion.rise;
  // const bounceHeight = 4;
  const height = Math.max(0, Math.min(frame.width * size.height / size.width, frame.height - headroom));
  const width = height * size.width / size.height;
  const top = frame.height - height;

  return (
    <View style={styles.frame} pointerEvents="none"
      onLayout={({ nativeEvent }) => setFrame(nativeEvent.layout)}
      accessible accessibilityLabel={`${characterName} · ${CINEMA_EXPRESSIONS[index]} 표정`}>
      {width > 0 && height > 0 && <Animated.View style={{ position: 'absolute', width, height, top,
        left: (frame.width - width) / 2, transform: [
          { translateY: breath.interpolate({ inputRange: [0, 1], outputRange: [0, -motion.rise] }) },
          // { translateY: nod.interpolate({ inputRange: [0, 1], outputRange: [0, -bounceHeight] }) },
        ] }}>
        <View style={styles.image}>{getCinemaFaceMotion(characterId) ? <SpriteFacePortrait characterId={characterId} expression={index} motionEnabled={!reduceMotion && active && focused} /> : <Image source={source} resizeMode="contain" accessible={false} style={styles.image} />}</View>
      </Animated.View>}
    </View>
  );
}

const styles = StyleSheet.create({
  frame: { ...StyleSheet.absoluteFill, overflow: 'hidden' },
  image: { width: '100%', height: '100%' },
});
