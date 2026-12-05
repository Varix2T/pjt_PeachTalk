import React, { useEffect, useRef, useState } from 'react';
import { ScrollView, TextInput, TouchableOpacity, View } from 'react-native';
import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import { AppHeader } from '../../components/common/AppHeader';
import { Icon } from '../../components/common/Icon';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { FieldError } from '../../components/common/FieldError';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { authService } from '../../services/authService';
import { showNotice } from '../../state/noticeStore';
import { colors } from '../../theme/colors';
import {
  AUTH_LIMITS, RESET_CODE_LENGTH, validatePasswordConfirm, validateResetCode, validateSignupPassword,
} from '../../utils/authValidation';
import {
  RESEND_INTERVAL_SECONDS, describeResetConfirmError, describeResetRequestError,
} from '../../utils/passwordResetErrors';
import { passwordResetStyles as styles } from './passwordResetStyles';

// 비밀번호 재설정 2단계: 인증 코드·새 비밀번호 입력 → 재설정 (S15P31C109-344, 서버 AUTH-9)
// 성공하면 서버는 토큰을 주지 않는다 → 완료 안내를 띄우고 로그인 화면으로 돌아가 이메일을 채워 둔다
// "코드 다시 받기"는 서버 재요청 간격(60초)에 맞춰 버튼을 잠근다. 이 화면에 들어온 시점에 코드를 막 받았다고 본다
export const PasswordResetConfirmScreen: React.FC = () => {
  const navigation = useNavigation();
  const route = useRoute<{ email: string }>();
  const email = route.params?.email ?? '';
  const submitting = useRef(false);
  const resending = useRef(false);

  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [passwordConfirm, setPasswordConfirm] = useState('');
  const [touched, setTouched] = useState({ code: false, password: false, passwordConfirm: false });
  const [isLoading, setIsLoading] = useState(false);
  const [isResending, setIsResending] = useState(false);
  const [codeServerError, setCodeServerError] = useState('');
  const [passwordServerError, setPasswordServerError] = useState('');
  const [errorMessage, setErrorMessage] = useState('');
  const [resent, setResent] = useState(false);
  const [secondsLeft, setSecondsLeft] = useState(RESEND_INTERVAL_SECONDS);

  // 이메일 없이 들어오면(정상 흐름에서는 없음) 이메일 입력 화면으로 돌아간다
  useEffect(() => {
    if (!email) navigation.goBack();
  }, [email]);

  // 코드 다시 받기 잠금 시간
  useEffect(() => {
    if (secondsLeft <= 0) return undefined;
    const timer = setTimeout(() => setSecondsLeft((left) => left - 1), 1000);
    return () => clearTimeout(timer);
  }, [secondsLeft]);

  const errors = {
    code: validateResetCode(code),
    password: validateSignupPassword(password),
    passwordConfirm: validatePasswordConfirm(password, passwordConfirm),
  };
  const formValid = !errors.code && !errors.password && !errors.passwordConfirm;
  const shown = {
    code: codeServerError || (touched.code ? errors.code : ''),
    password: passwordServerError || (touched.password ? errors.password : ''),
    passwordConfirm: touched.passwordConfirm ? errors.passwordConfirm : '',
  };

  const clearServerErrors = () => {
    setCodeServerError('');
    setPasswordServerError('');
    setErrorMessage('');
  };

  // 숫자만 받는다 (붙여 넣은 코드의 공백·하이픈도 지운다)
  const handleCodeChange = (value: string) => {
    setCode(value.replace(/[^0-9]/g, '').slice(0, RESET_CODE_LENGTH));
    clearServerErrors();
    if (!touched.code) setTouched((previous) => ({ ...previous, code: true }));
  };
  const handlePasswordChange = (value: string) => {
    setPassword(value);
    clearServerErrors();
    if (!touched.password) setTouched((previous) => ({ ...previous, password: true }));
  };
  const handlePasswordConfirmChange = (value: string) => {
    setPasswordConfirm(value);
    clearServerErrors();
    if (!touched.passwordConfirm) setTouched((previous) => ({ ...previous, passwordConfirm: true }));
  };

  const handleSubmit = async () => {
    if (submitting.current || resending.current) return;
    if (!formValid) {
      setTouched({ code: true, password: true, passwordConfirm: true });
      return;
    }
    submitting.current = true;
    setIsLoading(true);
    clearServerErrors();
    try {
      await authService.resetPassword({ email, code, newPassword: password });
      showNotice('비밀번호가 바뀌었어요. 새 비밀번호로 로그인해 주세요.', { kind: 'success' });
      // 쌓여 있는 재설정 화면을 닫고 로그인 화면으로 돌아간다
      navigation.navigate('Login', { email }, { pop: true });
    } catch (error) {
      const failure = describeResetConfirmError(error);
      setCodeServerError(failure.codeError);
      setPasswordServerError(failure.passwordError);
      setErrorMessage(failure.message);
    } finally {
      submitting.current = false;
      setIsLoading(false);
    }
  };

  const handleResend = async () => {
    if (resending.current || submitting.current || secondsLeft > 0) return;
    resending.current = true;
    setIsResending(true);
    clearServerErrors();
    try {
      await authService.requestPasswordReset(email);
      // 새 코드를 받으면 이전 코드는 쓸 수 없다
      setCode('');
      setTouched((previous) => ({ ...previous, code: false }));
      setResent(true);
      setSecondsLeft(RESEND_INTERVAL_SECONDS);
    } catch (error) {
      const failure = describeResetRequestError(error);
      setErrorMessage(failure.message || failure.emailError);
      // 429면 서버 쪽 간격이 남아 있으니 다시 잠근다
      if (failure.tooMany) setSecondsLeft(RESEND_INTERVAL_SECONDS);
    } finally {
      resending.current = false;
      setIsResending(false);
    }
  };

  const busy = isLoading || isResending;
  // 잠금 중에는 흐린 글씨로 언제 다시 받을 수 있는지 알려 주고, 풀리면 강조색 버튼으로 바꾼다
  // (코드 유효 시간 10분과 헷갈리지 않게 숫자만 따로 보여 주지 않는다)
  const resendLocked = secondsLeft > 0;
  const resendLabel = isResending
    ? '인증 코드를 보내는 중...'
    : resendLocked
      ? `${secondsLeft}초 후에 코드를 다시 받을 수 있어요`
      : '인증 코드 다시 받기';

  return (
    <KeyboardScreen style={styles.container} testID="password-reset-confirm-screen">
      <AppHeader title="비밀번호 재설정" onBack={() => navigation.goBack()} />

      <ScrollView
        contentContainerStyle={styles.scrollContent}
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="on-drag"
      >
        <Text style={styles.introTitle} accessibilityRole="header">새 비밀번호 설정</Text>
        <Text style={styles.introSubtitle}>메일로 받은 6자리 인증 코드와 새 비밀번호를 입력해 주세요.</Text>

        <View style={styles.notice} accessibilityLiveRegion="polite">
          <Icon name="mail" size={18} color={colors.textSecondary} />
          <Text style={styles.noticeText}>
            {resent
              ? `${email}로 새 인증 코드를 보냈어요. 이전 코드는 쓸 수 없어요.`
              : `${email}로 보낸 인증 코드를 확인해 주세요.`}
            {' '}코드는 10분 동안 쓸 수 있어요. 메일이 오지 않으면 스팸함을 확인해 주세요.
          </Text>
        </View>

        <Text style={styles.inputLabel}>인증 코드</Text>
        <View style={[styles.inputWrapper, shown.code ? styles.inputWrapperError : null]}>
          <Icon name="check" size={18} color={colors.textSecondary} />
          <TextInput
            style={styles.textInput}
            placeholder="숫자 6자리"
            placeholderTextColor={colors.textMuted}
            value={code}
            onChangeText={handleCodeChange}
            keyboardType="number-pad"
            textContentType="oneTimeCode"
            autoComplete="one-time-code"
            maxLength={RESET_CODE_LENGTH}
            editable={!busy}
            accessibilityLabel="인증 코드 입력"
          />
        </View>
        <FieldError message={shown.code} />

        <TouchableOpacity
          style={styles.linkButton}
          onPress={handleResend}
          accessibilityRole="button"
          accessibilityState={{ disabled: busy || resendLocked }}
          disabled={busy || resendLocked}
        >
          <Text style={busy || resendLocked ? styles.linkTextDisabled : styles.linkTextResend}>{resendLabel}</Text>
        </TouchableOpacity>

        <Text style={styles.inputLabel}>새 비밀번호 (영문·숫자 포함 8~64자)</Text>
        <View style={[styles.inputWrapper, shown.password ? styles.inputWrapperError : null]}>
          <Icon name="lock" size={18} color={colors.textSecondary} />
          <TextInput
            style={styles.textInput}
            placeholder="새 비밀번호"
            placeholderTextColor={colors.textMuted}
            value={password}
            onChangeText={handlePasswordChange}
            secureTextEntry
            textContentType="newPassword"
            autoComplete="password-new"
            maxLength={AUTH_LIMITS.passwordMax}
            editable={!busy}
            accessibilityLabel="새 비밀번호 입력"
          />
        </View>
        <FieldError message={shown.password} />

        <Text style={styles.inputLabel}>새 비밀번호 확인</Text>
        <View style={[styles.inputWrapper, shown.passwordConfirm ? styles.inputWrapperError : null]}>
          <Icon name="check" size={18} color={colors.textSecondary} />
          <TextInput
            style={styles.textInput}
            placeholder="새 비밀번호 다시 입력"
            placeholderTextColor={colors.textMuted}
            value={passwordConfirm}
            onChangeText={handlePasswordConfirmChange}
            secureTextEntry
            textContentType="newPassword"
            maxLength={AUTH_LIMITS.passwordMax}
            returnKeyType="done"
            onSubmitEditing={handleSubmit}
            editable={!busy}
            accessibilityLabel="새 비밀번호 확인 입력"
          />
        </View>
        <FieldError message={shown.passwordConfirm} />

        <FieldError message={errorMessage} />

        <PrimaryButton
          title="비밀번호 바꾸기"
          onPress={handleSubmit}
          isLoading={isLoading}
          disabled={!formValid || isResending}
          size="lg"
          style={styles.submitBtn}
        />
      </ScrollView>
    </KeyboardScreen>
  );
};
