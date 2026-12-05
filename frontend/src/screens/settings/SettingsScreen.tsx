import { Text } from '../../components/common/AppText';
import React, { useEffect, useRef, useState } from 'react';
import {
  View,
  StyleSheet,
  ScrollView,
  TextInput,
  Modal,
  Pressable,
  Keyboard,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useApp } from '../../state/AppContext';
import { useNavigation } from '../../navigation/NavigationContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { SettingsRow } from '../../components/common/SettingsRow';
import { SectionCard } from '../../components/common/SectionCard';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { authService } from '../../services/authService';
import { showNotice } from '../../state/noticeStore';
import { useNotificationSettings } from '../../state/useNotificationSettings';
import { getAppVersion } from '../../utils/appVersion';

export const SettingsScreen: React.FC = () => {
  const { logout, user } = useApp();
  const navigation = useNavigation();
  const notifications = useNotificationSettings(user.id);
  const insets = useSafeAreaInsets();
  const passwordInput = useRef<TextInput>(null);
  const passwordFocusTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const withdrawalInProgress = useRef(false);

  const [isLogoutDialogVisible, setIsLogoutDialogVisible] = useState(false);
  const [isDeleteAccountDialogVisible, setIsDeleteAccountDialogVisible] = useState(false);
  const [withdrawPassword, setWithdrawPassword] = useState('');
  const [confirmPaid, setConfirmPaid] = useState(false);
  const [withdrawing, setWithdrawing] = useState(false);
  const [withdrawError, setWithdrawError] = useState('');

  const clearPasswordFocus = () => {
    if (passwordFocusTimer.current === null) return;
    clearTimeout(passwordFocusTimer.current);
    passwordFocusTimer.current = null;
  };

  useEffect(() => clearPasswordFocus, []);

  const focusPasswordInput = () => {
    clearPasswordFocus();
    // Android 모달이 창 포커스를 얻은 뒤 다시 포커스해야 키보드가 열린다.
    passwordFocusTimer.current = setTimeout(() => {
      passwordFocusTimer.current = null;
      passwordInput.current?.blur();
      passwordInput.current?.focus();
    }, 150);
  };

  const handleLogout = async () => {
    setIsLogoutDialogVisible(false);
    try { await logout(); }
    catch { showNotice('기기에서 로그아웃했습니다. 서버 로그아웃 요청은 완료하지 못했습니다.', { kind: 'error' }); }
  };

  const closeWithdrawal = () => {
    if (withdrawalInProgress.current) return;
    clearPasswordFocus();
    Keyboard.dismiss();
    setIsDeleteAccountDialogVisible(false);
    setWithdrawPassword('');
    setConfirmPaid(false);
    setWithdrawError('');
  };

  const handleDeleteAccount = async () => {
    if (withdrawalInProgress.current) return;
    if (!withdrawPassword) {
      setWithdrawError('현재 비밀번호를 입력해주세요.');
      focusPasswordInput();
      return;
    }
    clearPasswordFocus();
    withdrawalInProgress.current = true;
    setWithdrawing(true);
    setWithdrawError('');
    try {
      await authService.withdraw({ password: withdrawPassword, confirmActiveSubscription: confirmPaid });
      Keyboard.dismiss();
      setWithdrawPassword('');
      setConfirmPaid(false);
      setIsDeleteAccountDialogVisible(false);
    } catch (failure) {
      setWithdrawError(failure instanceof Error ? failure.message : '회원 탈퇴를 처리하지 못했습니다.');
    } finally {
      withdrawalInProgress.current = false;
      setWithdrawing(false);
    }
  };

  return (
    <View style={styles.container}>
      <AppHeader
        title="환경 설정"
        onBack={() => navigation.goBack()}
        backgroundColor={colors.membershipBackground}
      />

      <ScrollView
        style={styles.scrollView}
        contentContainerStyle={styles.scrollContent}
        showsVerticalScrollIndicator={false}
      >
        <SectionCard title="기본정보" bordered={false}>
          <SettingsRow style={styles.settingsRow}
            label="프로필 수정"
            borderBottom={false}
            onPress={() => navigation.navigate('ProfileEdit')}
          />
        </SectionCard>

        <SectionCard title="구독·결제" bordered={false}>
          <SettingsRow style={styles.settingsRow} label="구독 관리" onPress={() => navigation.navigate('Subscription')} />
          <SettingsRow style={styles.settingsRow}
            label="결제 내역"
            borderBottom={false}
            onPress={() => navigation.navigate('PaymentHistory')}
          />
        </SectionCard>

        <SectionCard title="알림" bordered={false}>
          <SettingsRow style={styles.settingsRow}
            label="야간 에티켓 시간 (23:00 ~ 08:00)"
            showChevron={false}
            borderBottom
          />
          {notifications.error && <View style={styles.notificationError}>
            <Text accessibilityRole="alert">{notifications.error}</Text>
            <PrimaryButton title="다시 불러오기" variant="secondary" size="sm" onPress={notifications.retry} />
          </View>}
          <SettingsRow style={styles.settingsRow}
            label="알림 일시정지 설정"
            hasSwitch
            switchLoading={notifications.loading && !notifications.settings}
            switchValue={notifications.paused}
            onSwitchChange={(paused) => { void notifications.setPaused(paused); }}
            disabled={!notifications.ready}
          />
          <SettingsRow style={styles.settingsRow}
            label="새 메시지 수신 알림"
            subLabel="캐릭터가 보낸 새 메시지를 푸시로 수신합니다"
            hasSwitch
            switchLoading={notifications.loading && !notifications.settings}
            switchValue={notifications.settings?.pushEnabled ?? false}
            onSwitchChange={(pushEnabled) => { void notifications.updateSettings({ pushEnabled }); }}
            disabled={!notifications.ready || notifications.paused}
          />
          <SettingsRow style={styles.settingsRow}
            label="캐릭터 선제 발화 알림"
            subLabel="캐릭터가 먼저 메시지를 보내는 기능을 설정합니다"
            hasSwitch
            switchLoading={notifications.loading && !notifications.settings}
            switchValue={notifications.settings?.proactiveEnabled ?? false}
            onSwitchChange={(proactiveEnabled) => { void notifications.updateSettings({ proactiveEnabled }); }}
            disabled={!notifications.ready || notifications.paused}
            borderBottom={false}
          />
        </SectionCard>

        <SectionCard title="기타" bordered={false}>
          <SettingsRow style={styles.settingsRow} label="버전정보" valueText={getAppVersion()} showChevron={false} />
          <SettingsRow style={styles.settingsRow} label="문의하기" onPress={() => navigation.navigate('CustomerSupport')} />
          <SettingsRow style={styles.settingsRow} label="개인정보처리방침" onPress={() => navigation.navigate('PrivacyPolicy')} />
          <SettingsRow style={styles.settingsRow}
            label="로그아웃"
            isDestructive
            onPress={() => setIsLogoutDialogVisible(true)}
          />
          <SettingsRow style={styles.settingsRow}
            label="회원 탈퇴"
            isDestructive
            borderBottom={false}
            onPress={() => setIsDeleteAccountDialogVisible(true)}
          />
        </SectionCard>

      </ScrollView>

      {/* 로그아웃 확인 다이얼로그 */}
      <ConfirmDialog
        visible={isLogoutDialogVisible}
        title="로그아웃"
        message="정말 피치톡에서 로그아웃하시겠습니까?"
        confirmText="로그아웃"
        isDestructive
        onConfirm={handleLogout}
        onCancel={() => setIsLogoutDialogVisible(false)}
      />

      {isDeleteAccountDialogVisible && (
        <Modal visible transparent animationType="slide" statusBarTranslucent navigationBarTranslucent
          onRequestClose={closeWithdrawal} onShow={focusPasswordInput}>
          <View style={styles.withdrawOverlay}>
            <Pressable style={StyleSheet.absoluteFill} onPress={closeWithdrawal} disabled={withdrawing}
              accessibilityRole="button" accessibilityLabel="회원 탈퇴 창 닫기" />
            <KeyboardScreen keyboardVerticalOffset={0} pointerEvents="box-none"
              style={[styles.withdrawPosition, { paddingTop: insets.top + spacing.lg }]}>
              <View style={[styles.withdrawSheet, { paddingBottom: Math.max(insets.bottom, spacing.lg) }]}
                accessibilityViewIsModal>
                <ScrollView style={styles.withdrawScroll} contentContainerStyle={styles.withdrawContent}
                  keyboardShouldPersistTaps="handled" bounces={false}>
                  <Text style={styles.withdrawTitle} accessibilityRole="header">회원 탈퇴</Text>
                  <Text style={styles.withdrawDescription}>
                    탈퇴하면 계정을 이용할 수 없습니다. 현재 비밀번호를 입력하고, 유료 구독 중이라면 탈퇴에 따른 이용 종료에 동의해주세요.
                  </Text>
                  <TextInput ref={passwordInput} value={withdrawPassword} onChangeText={setWithdrawPassword}
                    showSoftInputOnFocus secureTextEntry autoCapitalize="none" autoCorrect={false}
                    autoComplete="current-password" textContentType="password" editable={!withdrawing}
                    placeholder="현재 비밀번호" placeholderTextColor={colors.textMuted}
                    accessibilityLabel="탈퇴 확인 비밀번호" style={styles.withdrawInput}
                    underlineColorAndroid="transparent" returnKeyType="done" onSubmitEditing={Keyboard.dismiss} />
                  <SettingsRow label="유료 구독 중 탈퇴에 동의합니다" borderBottom={false} hasSwitch
                    switchValue={confirmPaid} onSwitchChange={setConfirmPaid} disabled={withdrawing}
                    style={styles.withdrawConsent} />
                  {!!withdrawError && <Text style={styles.withdrawError} accessibilityRole="alert">{withdrawError}</Text>}
                  <View style={styles.withdrawActions}>
                    <PrimaryButton title="취소" variant="secondary" onPress={closeWithdrawal}
                      disabled={withdrawing} style={styles.withdrawButton} />
                    <PrimaryButton title="탈퇴하기" variant="danger" onPress={handleDeleteAccount}
                      isLoading={withdrawing} style={styles.withdrawButton} />
                  </View>
                </ScrollView>
              </View>
            </KeyboardScreen>
          </View>
        </Modal>
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.membershipBackground,
  },
  scrollView: {
    flex: 1,
  },
  scrollContent: {
    paddingVertical: spacing.sm,
    paddingBottom: spacing.xxl,
  },
  settingsRow: { minHeight: 52, paddingVertical: spacing.sm },
  notificationError: { padding: spacing.lg, gap: spacing.sm },
  withdrawOverlay: { flex: 1, backgroundColor: 'rgba(0, 0, 0, 0.45)' },
  withdrawPosition: { justifyContent: 'flex-end' },
  withdrawSheet: { width: '100%', maxHeight: '100%', backgroundColor: colors.white,
    borderTopLeftRadius: 24, borderTopRightRadius: 24 },
  withdrawScroll: { flexGrow: 0, flexShrink: 1 },
  withdrawContent: { paddingHorizontal: spacing.xl, paddingTop: spacing.xxl },
  withdrawTitle: { fontSize: fontSize.title, fontWeight: fontWeight.bold, color: colors.textPrimary, marginBottom: spacing.md },
  withdrawDescription: { fontSize: fontSize.sm, lineHeight: 20, color: colors.textSecondary, marginBottom: spacing.lg },
  withdrawInput: { minHeight: 48, borderWidth: 1, borderColor: colors.peachBorder, borderRadius: 12,
    paddingHorizontal: spacing.md, paddingVertical: spacing.md, color: colors.textPrimary, fontSize: fontSize.base },
  withdrawConsent: { paddingHorizontal: 0 },
  withdrawError: { fontSize: fontSize.sm, lineHeight: 20, color: colors.error, marginBottom: spacing.sm },
  withdrawActions: { flexDirection: 'row', gap: spacing.sm, marginTop: spacing.sm },
  withdrawButton: { flex: 1 },
});

export default SettingsScreen;
