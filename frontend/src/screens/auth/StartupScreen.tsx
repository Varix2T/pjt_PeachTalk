import React, { useEffect, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import * as SplashScreen from 'expo-splash-screen';
import { AuthCopyright, AuthLogo } from '../../components/auth/AuthBrand';

export function StartupScreen({ onFinish }: { onFinish: () => void }) {
  const [isLaidOut, setIsLaidOut] = useState(false);
  const [isLogoReady, setIsLogoReady] = useState(false);

  useEffect(() => {
    if (!isLaidOut || !isLogoReady) return;
    // React 화면과 로고가 준비된 뒤 네이티브 시작 화면을 넘겨 빈 화면을 방지한다.
    void SplashScreen.hideAsync().catch(() => {});
    const timer = setTimeout(onFinish, 1400);
    return () => clearTimeout(timer);
  }, [isLaidOut, isLogoReady, onFinish]);

  return (
    <View style={styles.container} onLayout={() => setIsLaidOut(true)} testID="startup-screen">
      <AuthLogo width={196} onLoadEnd={() => setIsLogoReady(true)} />
      <View style={styles.footer}><AuthCopyright /></View>
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  footer: { position: 'absolute', bottom: 24, left: 24, right: 24 },
});
