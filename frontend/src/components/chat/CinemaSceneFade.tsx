import React, { useId } from 'react';
import { StyleSheet } from 'react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';

/** Continuous tint only: keep the character visible through the bottom of the scene. */
export function CinemaSceneFade({ width, height }: { width: number; height: number }) {
  const id = `sceneWash${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  if (width <= 0 || height <= 0) return null;
  return <Svg width="100%" height="100%" viewBox={`0 0 ${width} ${height}`} style={StyleSheet.absoluteFill} pointerEvents="none">
    <Defs><LinearGradient id={id} x1="0%" y1="0%" x2="0%" y2="100%">
      <Stop offset="0.55" stopColor="#ffe2ef" stopOpacity="0" />
      <Stop offset="1" stopColor="#ffe2ef" stopOpacity="0.12" />
    </LinearGradient></Defs>
    <Rect width={width} height={height} fill={`url(#${id})`} />
  </Svg>;
}
