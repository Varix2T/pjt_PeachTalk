import React, { useId, useState } from 'react';
import { View, StyleSheet, TouchableOpacity, type GestureResponderEvent } from 'react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { Text } from '../common/AppText';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';

function hexToHsv(hex: string) {
  const channels = /^#[0-9a-f]{6}$/i.test(hex) ? hex.slice(1).match(/.{2}/g) : null;
  const [red, green, blue] = channels?.length === 3
    ? channels.map((channel) => parseInt(channel, 16) / 255)
    : [1, 1, 1];
  const value = Math.max(red, green, blue);
  const difference = value - Math.min(red, green, blue);
  let hue = 0;
  if (difference > 0) {
    if (value === red) hue = ((green - blue) / difference) % 6;
    else if (value === green) hue = (blue - red) / difference + 2;
    else hue = (red - green) / difference + 4;
  }
  return { hue: (hue * 60 + 360) % 360, saturation: value === 0 ? 0 : difference / value, value };
}

function hsvToHex(hue: number, saturation: number, value: number) {
  const chroma = value * saturation;
  const secondary = chroma * (1 - Math.abs((hue / 60) % 2 - 1));
  const minimum = value - chroma;
  const sectors = [
    [chroma, secondary, 0], [secondary, chroma, 0], [0, chroma, secondary],
    [0, secondary, chroma], [secondary, 0, chroma], [chroma, 0, secondary],
  ];
  return `#${sectors[Math.floor(hue / 60) % 6]
    .map((channel) => Math.round((channel + minimum) * 255).toString(16).padStart(2, '0'))
    .join('').toUpperCase()}`;
}

const clamp = (value: number) => Math.max(0, Math.min(1, value));

export function BackgroundColorPicker({ value, onApply }: { value: string; onApply: (color: string) => void }) {
  const [selection, setSelection] = useState(() => hexToHsv(value));
  const [panelSize, setPanelSize] = useState({ width: 0, height: 0 });
  const [hueWidth, setHueWidth] = useState(0);
  const id = `backgroundColor${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  const selectedColor = hsvToHex(selection.hue, selection.saturation, selection.value);

  const selectShade = (event: GestureResponderEvent) => {
    if (panelSize.width <= 0 || panelSize.height <= 0) return;
    const { locationX, locationY } = event.nativeEvent;
    setSelection((previous) => ({ ...previous,
      saturation: clamp(locationX / panelSize.width), value: 1 - clamp(locationY / panelSize.height) }));
  };
  const selectHue = (event: GestureResponderEvent) => {
    if (hueWidth <= 0) return;
    const hue = clamp(event.nativeEvent.locationX / hueWidth) * 359.99;
    setSelection((previous) => ({ ...previous, hue }));
  };

  return <View style={styles.container}>
    <View style={styles.shadePanel}
      onLayout={({ nativeEvent }) => setPanelSize(nativeEvent.layout)}
      onStartShouldSetResponder={() => true} onResponderTerminationRequest={() => false}
      onResponderGrant={selectShade} onResponderMove={selectShade}
      accessible accessibilityLabel="색상표, 좌우로 채도, 위아래로 밝기를 선택하세요">
      <Svg width="100%" height="100%" pointerEvents="none">
        <Defs>
          <LinearGradient id={`${id}white`} x1="0%" y1="0%" x2="100%" y2="0%">
            <Stop offset="0" stopColor="#FFFFFF" />
            <Stop offset="1" stopColor={hsvToHex(selection.hue, 1, 1)} />
          </LinearGradient>
          <LinearGradient id={`${id}black`} x1="0%" y1="0%" x2="0%" y2="100%">
            <Stop offset="0" stopColor="#000000" stopOpacity="0" />
            <Stop offset="1" stopColor="#000000" />
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#${id}white)`} />
        <Rect width="100%" height="100%" fill={`url(#${id}black)`} />
      </Svg>
      <View pointerEvents="none" style={[styles.cursor, {
        left: selection.saturation * panelSize.width - 9,
        top: (1 - selection.value) * panelSize.height - 9,
        backgroundColor: selectedColor,
      }]} />
    </View>
    <View style={styles.hueBar}
      onLayout={({ nativeEvent }) => setHueWidth(nativeEvent.layout.width)}
      onStartShouldSetResponder={() => true} onResponderTerminationRequest={() => false}
      onResponderGrant={selectHue} onResponderMove={selectHue}
      accessibilityRole="adjustable" accessibilityLabel="색조"
      accessibilityValue={{ min: 0, max: 360, now: Math.round(selection.hue) }}
      accessibilityActions={[{ name: 'increment' }, { name: 'decrement' }]}
      onAccessibilityAction={({ nativeEvent }) => setSelection((previous) => ({ ...previous,
        hue: (previous.hue + (nativeEvent.actionName === 'increment' ? 5 : -5) + 360) % 360 }))}>
      <Svg width="100%" height="100%" pointerEvents="none">
        <Defs>
          <LinearGradient id={`${id}hue`} x1="0%" y1="0%" x2="100%" y2="0%">
            {['#FF0000', '#FFFF00', '#00FF00', '#00FFFF', '#0000FF', '#FF00FF', '#FF0000']
              .map((color, index) => <Stop key={color + index} offset={index / 6} stopColor={color} />)}
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#${id}hue)`} />
      </Svg>
      <View pointerEvents="none" style={[styles.hueCursor, { left: selection.hue / 360 * hueWidth - 4 }]} />
    </View>
    <View style={styles.footer}>
      <View style={[styles.preview, { backgroundColor: selectedColor }]} />
      <Text style={styles.colorValue}>{selectedColor}</Text>
      <TouchableOpacity style={styles.applyButton} onPress={() => onApply(selectedColor)} accessibilityRole="button">
        <Text style={styles.applyText}>적용</Text>
      </TouchableOpacity>
    </View>
  </View>;
}

const styles = StyleSheet.create({
  container: { gap: spacing.sm, paddingVertical: spacing.sm },
  shadePanel: { height: 180, borderRadius: 8, overflow: 'hidden' },
  cursor: { position: 'absolute', width: 18, height: 18, borderRadius: 9, borderWidth: 2, borderColor: colors.white,
    shadowColor: '#000000', shadowOpacity: 0.5, shadowRadius: 2, shadowOffset: { width: 0, height: 1 }, elevation: 2 },
  hueBar: { height: 44, borderRadius: 8, overflow: 'hidden' },
  hueCursor: { position: 'absolute', top: 0, bottom: 0, width: 8, borderRadius: 4, borderWidth: 2, borderColor: colors.white },
  footer: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm },
  preview: { width: 36, height: 36, borderRadius: 8 },
  colorValue: { flex: 1, color: colors.textPrimary, fontSize: fontSize.body },
  applyButton: { minHeight: 44, paddingHorizontal: spacing.lg, justifyContent: 'center', borderRadius: 8, backgroundColor: colors.peachPrimary },
  applyText: { color: colors.white, fontSize: fontSize.base, fontWeight: fontWeight.bold },
});
