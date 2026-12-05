import { Text } from '../common/AppText';
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, Linking, Modal, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import { WebView, type WebViewMessageEvent } from 'react-native-webview';
import type { ShouldStartLoadRequest } from 'react-native-webview/lib/WebViewTypes';
import { AppHeader } from '../common/AppHeader';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';
import { TOSS_CLIENT_KEY } from '../../services/apiConfig';
import {
  BILLING_PAGE_ORIGIN, billingResultFromError, buildBillingAuthHtml, classifyBillingNavigation,
  convertIntentUrl, type BillingResult,
} from '../../services/tossBilling';

interface TossBillingAuthModalProps {
  visible: boolean;
  // 주문 생성(POST /payments/orders) 응답의 customerKey. 등록창과 구독 시작에 같은 값을 쓴다
  customerKey: string;
  // 성공·취소·실패 중 하나로 한 번만 호출된다. 닫는 것은 부모가 visible로 정한다
  onResult: (result: BillingResult) => void;
}

// 카드사·간편결제 앱을 연다. 앱이 없으면 스토어·대체 주소로, 그것도 안 되면 그대로 둔다 (등록창에서 다른 방법 선택 가능)
async function openExternal(url: string) {
  const { appUrl, fallbackUrl } = convertIntentUrl(url);
  try {
    if (!appUrl) throw new Error('no app url');
    await Linking.openURL(appUrl);
  } catch {
    if (fallbackUrl) await Linking.openURL(fallbackUrl).catch(() => {});
  }
}

// 토스 카드 등록창 (S15P31C109-289). WebView에서 토스 JS SDK로 requestBillingAuth를 열고 결과 주소를 가로챈다
export const TossBillingAuthModal: React.FC<TossBillingAuthModalProps> = ({ visible, customerKey, onResult }) => {
  const [isLoading, setIsLoading] = useState(true);
  const finished = useRef(false);

  // 열 때마다 새로 시작한다 (이전 결과 보고 여부 초기화)
  useEffect(() => {
    if (visible) { finished.current = false; setIsLoading(true); }
  }, [visible, customerKey]);

  const page = useMemo(() => {
    try { return { html: buildBillingAuthHtml(TOSS_CLIENT_KEY, customerKey) }; }
    catch (error) { return { error: error instanceof Error ? error.message : '카드 등록창을 열지 못했어요.' }; }
  }, [customerKey]);

  const finish = (result: BillingResult) => {
    if (finished.current) return;
    finished.current = true;
    onResult(result);
  };

  // 키가 없으면 등록창을 띄우지 않고 바로 실패로 알린다
  useEffect(() => {
    if (visible && 'error' in page) finish({ type: 'fail', code: 'TOSS_NOT_CONFIGURED', message: page.error ?? '' });
  }, [visible, page]);

  const handleNavigation = (request: ShouldStartLoadRequest): boolean => {
    const navigation = classifyBillingNavigation(request.url, customerKey);
    switch (navigation.action) {
      case 'result': finish(navigation.result); return false;
      case 'load': return true;
      case 'external': void openExternal(navigation.url); return false;
      default: return false;
    }
  };

  const handleMessage = (event: WebViewMessageEvent) => {
    try {
      const data = JSON.parse(event.nativeEvent.data) as { code?: unknown; message?: unknown };
      finish(billingResultFromError(data.code, data.message));
    } catch {
      finish(billingResultFromError(undefined, undefined));
    }
  };

  if (!visible || !('html' in page)) return null;

  return (
    <Modal visible animationType="slide" statusBarTranslucent onRequestClose={() => finish({ type: 'cancel' })}>
      <SafeAreaView style={styles.safeArea} edges={['top', 'bottom']}>
        <AppHeader
          title="카드 등록"
          backgroundColor={colors.white}
          subtitle={TOSS_CLIENT_KEY.startsWith('test_') ? '토스페이먼츠 테스트 모드' : '토스페이먼츠'}
          rightActions={[{ icon: 'close', onPress: () => finish({ type: 'cancel' }), accessibilityLabel: '카드 등록 닫기' }]}
        />
        <View style={styles.body}>
          <WebView
            source={{ html: page.html ?? '', baseUrl: BILLING_PAGE_ORIGIN + '/' }}
            originWhitelist={['*']}
            javaScriptEnabled
            domStorageEnabled
            setSupportMultipleWindows={false}
            onShouldStartLoadWithRequest={handleNavigation}
            onMessage={handleMessage}
            onLoadEnd={() => setIsLoading(false)}
            onError={() => finish(billingResultFromError(undefined, undefined))}
            style={styles.webView}
          />
          {isLoading && (
            <View style={styles.loading} pointerEvents="none">
              <ActivityIndicator color={colors.peachPrimary} />
              <Text style={styles.loadingText}>카드 등록창을 여는 중이에요</Text>
            </View>
          )}
        </View>
      </SafeAreaView>
    </Modal>
  );
};

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: colors.white },
  body: { flex: 1 },
  webView: { flex: 1, backgroundColor: '#FFFFFF' },
  loading: {
    position: 'absolute', top: 0, right: 0, bottom: 0, left: 0,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#FFFFFF',
  },
  loadingText: { marginTop: spacing.sm, fontSize: fontSize.sm, color: colors.textSecondary },
});

export default TossBillingAuthModal;
