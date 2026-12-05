import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import React, { useEffect, useRef, useState } from 'react';
import {
  View,
  TextInput,
  StyleSheet,
  TouchableOpacity,
  ScrollView,
} from 'react-native';
import { useApp } from '../../state/AppContext';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Icon } from '../../components/common/Icon';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { AuthCopyright, AuthLogo } from '../../components/auth/AuthBrand';
import { FieldError } from '../../components/common/FieldError';
import { AUTH_LIMITS, validateEmail, validateLoginPassword } from '../../utils/authValidation';

export const LoginScreen: React.FC = () => {
  const { login } = useApp();
  const navigation = useNavigation();
  const route = useRoute<{ email?: string } | undefined>();
  const passwordInput = useRef<TextInput>(null);
  const isSubmitting = useRef(false);

  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [isLoading, setIsLoading] = useState(false);
  // 로그인 실패(401 등) 같은 서버 오류는 칸이 아니라 버튼 위에 보여 준다
  const [errorMessage, setErrorMessage] = useState('');
  // 칸 아래 오류는 그 칸에 한 번이라도 입력한 뒤부터 보여 준다 (S15P31C109-300)
  const [touched, setTouched] = useState({ email: false, password: false });

  // 비밀번호 재설정을 마치고 돌아오면 그 이메일을 채우고 비밀번호 칸은 비운다 (S15P31C109-344)
  const returnedEmail = route.params?.email;
  useEffect(() => {
    if (!returnedEmail) return;
    setEmail(returnedEmail);
    setPassword('');
    setErrorMessage('');
    setTouched({ email: true, password: false });
  }, [returnedEmail]);

  // 비밀번호 찾기: 입력해 둔 이메일을 넘겨 재설정 화면을 연다 (S15P31C109-344)
  const openPasswordReset = () => {
    const typed = email.trim();
    navigation.navigate('PasswordResetRequest', typed ? { email: typed } : undefined);
  };

  // 이메일은 가입과 같은 규칙, 비밀번호는 비어 있는지만 본다 (서버 LoginRequest와 같음)
  const errors = { email: validateEmail(email), password: validateLoginPassword(password) };
  const formValid = !errors.email && !errors.password;
  const shown = {
    email: touched.email ? errors.email : '',
    password: touched.password ? errors.password : '',
  };

  const handleEmailChange = (value: string) => {
    setEmail(value);
    setErrorMessage('');
    if (!touched.email) setTouched((previous) => ({ ...previous, email: true }));
  };
  const handlePasswordChange = (value: string) => {
    setPassword(value);
    setErrorMessage('');
    if (!touched.password) setTouched((previous) => ({ ...previous, password: true }));
  };

  const submitLogin = async (loginEmail: string, loginPassword: string) => {
    if (isSubmitting.current) return;
    isSubmitting.current = true;
    setErrorMessage('');
    setIsLoading(true);
    try {
      await login(loginEmail, loginPassword);
    } catch (error) {
      setErrorMessage(error instanceof Error ? error.message : '로그인에 실패했습니다. 다시 시도해주세요.');
    } finally {
      isSubmitting.current = false;
      setIsLoading(false);
    }
  };

  // 버튼은 칸이 모두 맞을 때만 켜진다. 키보드의 이동 버튼으로 들어오면 두 칸의 오류를 보여 주고 멈춘다
  const handleLogin = async () => {
    if (!formValid) {
      setTouched({ email: true, password: true });
      return;
    }
    await submitLogin(email.trim(), password);
  };

  return (
    <KeyboardScreen
      style={styles.container}
      testID="login-screen"
    >
      <ScrollView
        contentContainerStyle={styles.scrollContent}
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="on-drag"
      >
        <View style={styles.main}>
          <View style={styles.formContainer}>
            <View style={styles.brandContainer}><AuthLogo /></View>
            <Text style={styles.title} accessibilityRole="header">로그인</Text>

            <Text style={styles.inputLabel}>이메일</Text>
            <View style={[styles.inputWrapper, shown.email ? styles.inputWrapperError : null]}>
              <TextInput
                style={styles.textInput}
                placeholder="이메일을 입력해 주세요"
                placeholderTextColor={colors.textMuted}
                accessibilityLabel="이메일"
                value={email}
                onChangeText={handleEmailChange}
                maxLength={AUTH_LIMITS.emailMax}
                keyboardType="email-address"
                autoCapitalize="none"
                autoCorrect={false}
                autoComplete="email"
                textContentType="username"
                returnKeyType="next"
                onSubmitEditing={() => passwordInput.current?.focus()}
                submitBehavior="submit"
                editable={!isLoading}
              />
            </View>
            <FieldError message={shown.email} />

            <Text style={[styles.inputLabel, styles.passwordLabel]}>비밀번호</Text>
            <View style={[styles.inputWrapper, shown.password ? styles.inputWrapperError : null]}>
              <TextInput
                ref={passwordInput}
                style={styles.textInput}
                placeholder="비밀번호를 입력해 주세요"
                placeholderTextColor={colors.textMuted}
                accessibilityLabel="비밀번호"
                value={password}
                onChangeText={handlePasswordChange}
                maxLength={AUTH_LIMITS.passwordMax}
                secureTextEntry={!showPassword}
                autoCapitalize="none"
                autoCorrect={false}
                autoComplete="current-password"
                textContentType="password"
                returnKeyType="go"
                onSubmitEditing={handleLogin}
                editable={!isLoading}
              />
              <TouchableOpacity
                onPress={() => setShowPassword((previous) => !previous)}
                style={styles.eyeButton}
                accessibilityRole="button"
                accessibilityLabel={showPassword ? '비밀번호 숨기기' : '비밀번호 보기'}
                disabled={isLoading}
              >
                <Icon name={showPassword ? 'eye-off' : 'eye'} size={22} color={colors.textMuted} />
              </TouchableOpacity>
            </View>
            <FieldError message={shown.password} />

            <TouchableOpacity
              style={styles.forgotPassword}
              onPress={openPasswordReset}
              accessibilityRole="button"
              disabled={isLoading}
            >
              <Text style={styles.linkText}>비밀번호 찾기</Text>
            </TouchableOpacity>

            {errorMessage ? (
              <View style={styles.errorContainer} accessibilityLiveRegion="polite" role="alert">
                <Icon name="alert" size={16} color={colors.error} />
                <Text style={styles.errorText}>{errorMessage}</Text>
              </View>
            ) : null}

            <PrimaryButton
              title="로그인"
              onPress={handleLogin}
              isLoading={isLoading}
              disabled={!formValid}
              size="lg"
              style={styles.loginButton}
              textStyle={styles.loginButtonText}
            />

            <View style={styles.signupPrompt}>
              <Text style={styles.linkText}>아직 회원이 아니신가요?</Text>
              <TouchableOpacity
                onPress={() => navigation.navigate('Register')}
                style={styles.signupLink}
                accessibilityRole="button"
                disabled={isLoading}
              >
                <Text style={styles.signupLinkText}>회원가입</Text>
              </TouchableOpacity>
            </View>
          </View>
        </View>

        <View style={styles.footer}>
          <TouchableOpacity style={styles.privacyLink} onPress={() => navigation.navigate('PrivacyPolicy')}
            accessibilityRole="button" accessibilityLabel="개인정보처리방침 보기">
            <Text style={styles.linkText}>개인정보처리방침</Text>
          </TouchableOpacity>
          <AuthCopyright />
        </View>
      </ScrollView>
    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1 },
  scrollContent: {
    flexGrow: 1,
    paddingHorizontal: 28,
    paddingTop: 64,
    paddingBottom: 44,
  },
  main: { flexGrow: 1, justifyContent: 'center' },
  formContainer: { width: '100%', maxWidth: 440, alignSelf: 'center' },
  brandContainer: { alignItems: 'center', marginBottom: spacing.xxxl },
  title: {
    color: colors.authAccent,
    fontSize: 32,
    fontWeight: fontWeight.bold,
    lineHeight: 44,
    textAlign: 'center',
    marginBottom: spacing.xxl,
  },
  inputLabel: {
    color: colors.authLabel,
    fontSize: fontSize.body,
    fontWeight: fontWeight.semibold,
    lineHeight: 20,
    marginBottom: spacing.sm,
    marginLeft: 3,
  },
  passwordLabel: { marginTop: spacing.xl },
  inputWrapper: {
    flexDirection: 'row',
    alignItems: 'center',
    minHeight: 48,
    borderRadius: 12,
    borderWidth: 1,
    borderColor: colors.authInputBorder,
    backgroundColor: colors.white,
    paddingLeft: spacing.lg,
    paddingRight: spacing.xs,
  },
  inputWrapperError: { borderColor: colors.error },
  textInput: {
    flex: 1,
    minWidth: 0,
    minHeight: 46,
    color: colors.textPrimary,
    fontSize: fontSize.base,
    paddingVertical: spacing.md,
    paddingRight: spacing.sm,
  },
  eyeButton: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  forgotPassword: { minHeight: 44, alignSelf: 'flex-end', justifyContent: 'center', marginBottom: spacing.xs },
  linkText: { color: colors.authLabel, fontSize: fontSize.sm, lineHeight: 20 },
  errorContainer: { flexDirection: 'row', alignItems: 'center', gap: spacing.xs, marginBottom: spacing.md },
  errorText: { flex: 1, color: colors.error, fontSize: fontSize.sm, lineHeight: 20 },
  loginButton: { backgroundColor: colors.authAccent, borderRadius: 16, minHeight: 48, paddingVertical: 10 },
  loginButtonText: { fontSize: fontSize.title },
  signupPrompt: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'center', marginTop: spacing.md },
  signupLink: { minHeight: 44, justifyContent: 'center', paddingHorizontal: spacing.sm },
  signupLinkText: { color: colors.authAccent, fontSize: fontSize.sm, fontWeight: fontWeight.bold },
  previewButton: { minHeight: 44, marginTop: spacing.sm },
  footer: { paddingTop: spacing.xxxl },
  privacyLink: { minHeight: 44, alignItems: 'center', justifyContent: 'center', marginBottom: spacing.sm },
});

export default LoginScreen;
