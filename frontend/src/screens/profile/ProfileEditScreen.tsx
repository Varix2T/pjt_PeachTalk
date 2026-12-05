import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import React, { useEffect, useRef, useState } from 'react';
import { CommonActions, useNavigation, usePreventRemove, type NavigationAction } from '@react-navigation/native';
import { Image as RemoteImage } from 'expo-image';
import {
  Keyboard,
  ScrollView,
  StyleSheet,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
import { useApp } from '../../state/AppContext';
import { pickProfileImage } from '../../services/profileImageService';
import type { ProfileImageKind } from '../../services/profileImageService';
import { ApiError } from '../../services/apiClient';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { Avatar } from '../../components/common/Avatar';
import { Icon } from '../../components/common/Icon';
import { showNotice } from '../../state/noticeStore';
import { useAuthImageSource } from '../../state/useAuthImageSource';
import type { RemoteImageSource } from '../../services/authImage';
import { FieldError } from '../../components/common/FieldError';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { AUTH_LIMITS, validateNickname } from '../../utils/authValidation';

export const ProfileEditScreen: React.FC = () => {
  const { user, updateUserProfile } = useApp();
  const navigation = useNavigation();
  const [name, setName] = useState(user.name);
  const [avatarImageUri, setAvatarImageUri] = useState(user.avatarImageUri || null);
  const [backgroundImageUri, setBackgroundImageUri] = useState(user.backgroundImageUri || null);
  // 서버 배경 이미지면 로그인 토큰이 붙는다. 새로 고른 기기 사진(file://)은 그대로 (S15P31C109-319)
  const backgroundSource = useAuthImageSource(backgroundImageUri);
  // 불러오지 못하면 기본 배경색을 보여 준다. 토큰이 재발급되면 다시 시도한다
  const [failedBackground, setFailedBackground] = useState<RemoteImageSource>();
  const [isSaving, setIsSaving] = useState(false);
  const [pendingAction, setPendingAction] = useState<NavigationAction | null>(null);
  const [confirmationAction, setConfirmationAction] = useState<NavigationAction | null>(null);
  const initialProfile = useRef({
    name: user.name.trim(),
    avatarImageUri: user.avatarImageUri || null,
    backgroundImageUri: user.backgroundImageUri || null,
  });
  const saveInProgress = useRef(false);
  const confirmationOpen = useRef(false);
  // 닉네임 칸을 한 번이라도 고친 뒤부터 규칙 오류를 보여 준다 (S15P31C109-300)
  const [nameTouched, setNameTouched] = useState(false);
  // 서버가 닉네임을 거부한 경우 닉네임 칸 아래에 보여 준다. 닉네임을 다시 고치면 지운다
  // NICKNAME_ALREADY_EXISTS(중복), NICKNAME_NOT_ALLOWED(가드레일 차단, 303)
  const [nicknameServerError, setNicknameServerError] = useState('');

  const nicknameRuleError = validateNickname(name);
  const nicknameError = (nameTouched && nicknameRuleError) || nicknameServerError;
  const hasUnsavedChanges = name.trim() !== initialProfile.current.name
    || avatarImageUri !== initialProfile.current.avatarImageUri
    || backgroundImageUri !== initialProfile.current.backgroundImageUri;

  usePreventRemove((hasUnsavedChanges || isSaving) && !pendingAction, ({ data }) => {
    if (saveInProgress.current || confirmationOpen.current) return;
    Keyboard.dismiss();
    confirmationOpen.current = true;
    setConfirmationAction(data.action);
  });

  useEffect(() => {
    if (pendingAction) navigation.dispatch(pendingAction);
  }, [navigation, pendingAction]);

  const handleNameChange = (value: string) => {
    setName(value);
    setNameTouched(true);
    setNicknameServerError('');
  };

  const choosePhoto = async (kind: ProfileImageKind) => {
    try {
      const uri = await pickProfileImage(kind);
      if (!uri) return;
      if (kind === 'avatar') setAvatarImageUri(uri);
      else setBackgroundImageUri(uri);
    } catch {
      showNotice('사진을 불러오지 못했습니다. 다시 시도해주세요.', { kind: 'error' });
    }
  };

  const handleSave = async (action: NavigationAction = CommonActions.goBack()) => {
    // 저장 버튼은 닉네임이 맞을 때만 켜지지만, 혹시 눌리면 닉네임 오류를 보여 주고 멈춘다
    if (saveInProgress.current) return;
    if (nicknameRuleError) {
      setNameTouched(true);
      return;
    }
    setNicknameServerError('');
    saveInProgress.current = true;
    setIsSaving(true);
    Keyboard.dismiss();
    try {
      await updateUserProfile({
        name: name.trim(),
        avatarImageUri,
        backgroundImageUri,
      });
      setPendingAction(action);
    } catch (err: any) {
      if (err instanceof ApiError && (err.code === 'NICKNAME_ALREADY_EXISTS' || err.code === 'NICKNAME_NOT_ALLOWED')) {
        setNicknameServerError(err.message);
        return;
      }
      showNotice(err?.message || '프로필 저장에 실패했습니다.', { kind: 'error' });
    } finally {
      saveInProgress.current = false;
      setIsSaving(false);
    }
  };

  const dismissConfirmation = () => {
    confirmationOpen.current = false;
    setConfirmationAction(null);
  };

  return (
    <KeyboardScreen style={styles.container}>
      <AppHeader
        title="프로필 편집"
        backgroundColor={colors.white}
        onBack={() => navigation.goBack()}
        rightActions={[{
          text: isSaving ? '저장 중' : '저장',
          onPress: () => { void handleSave(); },
          disabled: isSaving || !!nicknameRuleError,
          accessibilityLabel: '프로필 저장',
        }]}
      />
      <ScrollView contentContainerStyle={styles.scrollContent} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag">
        <View style={[styles.cover, { backgroundColor: user.avatarBgColor || colors.backgroundTertiary }]}>
          {backgroundSource && backgroundSource !== failedBackground ? (
            // expo-image: 서버 배경 이미지에 로그인 헤더를 실어 보낸다 (react-native Image는 Expo Go Android에서 헤더를 싣지 않음)
            <RemoteImage source={backgroundSource} style={StyleSheet.absoluteFill} contentFit="cover"
              onError={() => setFailedBackground(backgroundSource)} />
          ) : null}
          <TouchableOpacity
            style={styles.coverCamera}
            onPress={() => choosePhoto('background')}
            accessibilityRole="button"
            accessibilityLabel="프로필 배경 사진 변경"
            disabled={isSaving}
          >
            <Icon name="camera" size={23} color="#FFFFFF" />
          </TouchableOpacity>
        </View>

        <View style={styles.details}>
          <View style={styles.avatarWrapper}>
            <View style={styles.avatarBorder}>
              <Avatar
                size={132}
                name={name}
                imageUrl={avatarImageUri}
                isUserPlaceholder
                backgroundColor={user.avatarPlaceholderColor || colors.avatarPlaceholder}
              />
            </View>
            <TouchableOpacity
              style={styles.avatarCamera}
              onPress={() => choosePhoto('avatar')}
              accessibilityRole="button"
              accessibilityLabel="프로필 사진 변경"
              disabled={isSaving}
            >
              <Icon name="camera" size={21} color="#FFFFFF" />
            </TouchableOpacity>
          </View>

          <View style={styles.fields}>
            <View style={styles.fieldRow}>
              <Text style={styles.fieldLabel}>닉네임</Text>
              <TextInput
                style={styles.fieldValue}
                value={name}
                onChangeText={handleNameChange}
                placeholder="닉네임을 입력해주세요."
                placeholderTextColor={colors.textMuted}
                maxLength={AUTH_LIMITS.nicknameMax}
                accessibilityLabel="닉네임 입력"
                editable={!isSaving}
                underlineColorAndroid="transparent"
              />
              <FieldError message={nicknameError} style={styles.fieldErrorRow} />
            </View>
            <View style={styles.fieldRow}>
              <Text style={styles.fieldLabel}>e-mail 계정</Text>
              <Text style={styles.fieldValue}>{user.email}</Text>
            </View>
            <View style={styles.fieldRow}>
              <Text style={styles.fieldLabel}>생일</Text>
              <TextInput
                style={styles.fieldValue}
                value={user.birthday || ''}
                editable={false}
                placeholder="YYYY-MM-DD"
                placeholderTextColor={colors.textMuted}
                keyboardType="numbers-and-punctuation"
                maxLength={10}
                accessibilityLabel="가입 시 등록한 생일"
                underlineColorAndroid="transparent"
              />
            </View>
          </View>
        </View>
      </ScrollView>
      <ConfirmDialog
        visible={!!confirmationAction}
        title="편집 나가기"
        message="화면을 나가면 변경사항은 저장되지 않습니다. 나가시겠습니까?"
        confirmText="확인"
        cancelText="취소"
        textButtons
        dialogStyle={styles.exitDialog}
        onCancel={dismissConfirmation}
        onConfirm={() => {
          setPendingAction(confirmationAction);
          dismissConfirmation();
        }}
      />
    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.white },
  scrollContent: { paddingBottom: spacing.xxl },
  cover: { height: 220 },
  coverCamera: {
    position: 'absolute', top: 18, right: 18,
    width: 44, height: 44, borderRadius: 22,
    alignItems: 'center', justifyContent: 'center',
    backgroundColor: 'rgba(0, 0, 0, 0.45)',
    borderWidth: 1, borderColor: 'rgba(255, 255, 255, 0.7)',
  },
  details: {
    marginTop: -20, backgroundColor: colors.white,
    minHeight: 620,
  },
  avatarWrapper: { alignSelf: 'center', marginTop: -70, marginBottom: spacing.md },
  avatarBorder: { padding: 4, borderRadius: 70, backgroundColor: '#FFFFFF' },
  avatarCamera: {
    position: 'absolute', right: 2, bottom: 8,
    width: 42, height: 42, borderRadius: 21,
    alignItems: 'center', justifyContent: 'center',
    backgroundColor: colors.peachPrimary, borderWidth: 2, borderColor: colors.white,
  },
  fields: { paddingHorizontal: spacing.xl },
  fieldRow: {
    minHeight: 92, paddingVertical: spacing.lg,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.borderLight,
  },
  fieldLabel: {
    color: colors.textMuted, fontSize: fontSize.sm, lineHeight: 20,
    textAlign: 'left', includeFontPadding: false, marginBottom: 10,
  },
  fieldValue: {
    color: colors.textPrimary, fontSize: fontSize.base, fontWeight: fontWeight.medium,
    lineHeight: 22, minHeight: 24, padding: 0,
    textAlign: 'left', textAlignVertical: 'center', includeFontPadding: false,
  },
  fieldErrorRow: { marginTop: 12 },
  exitDialog: {
    backgroundColor: colors.white, borderRadius: 24,
    padding: spacing.xxl, maxWidth: 360,
  },
});

export default ProfileEditScreen;
