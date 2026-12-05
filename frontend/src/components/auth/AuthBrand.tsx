import { Text } from '../common/AppText';
import React from 'react';
import { Image, StyleSheet} from 'react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { colors } from '../../theme/colors';

export function AuthBackground() {
  return (
    <Svg style={StyleSheet.absoluteFill} width="100%" height="100%" pointerEvents="none" accessible={false}>
      <Defs>
        <LinearGradient id="authBackground" x1="0" y1="0" x2="1" y2="1">
          <Stop offset="0" stopColor={colors.backgroundSecondary} />
          <Stop offset="0.5" stopColor={colors.peachLight} />
          <Stop offset="1" stopColor={colors.backgroundSecondary} />
        </LinearGradient>
      </Defs>
      <Rect width="100%" height="100%" fill="url(#authBackground)" />
    </Svg>
  );
}

export function AuthLogo({ width = 160, onLoadEnd }: { width?: number; onLoadEnd?: () => void }) {
  return (
    <Image
      source={require('../../../assets/peachtalk-logo.png')}
      style={{ width, height: width * 0.72 }}
      resizeMode="cover"
      accessibilityLabel="피치톡 로고"
      onLoadEnd={onLoadEnd}
    />
  );
}

export function AuthCopyright() {
  return <Text style={styles.copyright}>© Peach Five</Text>;
}

const styles = StyleSheet.create({
  copyright: { color: colors.authCopyright, fontSize: 12, lineHeight: 20, textAlign: 'center' },
});
