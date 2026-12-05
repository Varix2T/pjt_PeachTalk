import React, { useRef, useState } from 'react';
import { ScrollView, TextInput, TouchableOpacity, View } from 'react-native';
import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import { AppHeader } from '../../components/common/AppHeader';
import { Icon } from '../../components/common/Icon';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { FieldError } from '../../components/common/FieldError';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { authService } from '../../services/authService';
import { colors } from '../../theme/colors';
import { AUTH_LIMITS, validateEmail } from '../../utils/authValidation';
import { describeResetRequestError } from '../../utils/passwordResetErrors';
import { passwordResetStyles as styles } from './passwordResetStyles';

// 비밀번호 재설정 1단계: 이메일 입력 → 인증 코드 요청 (S15P31C109-344, 서버 AUTH-8)
// 서버는 가입 여부와 상관없이 204를 준다 → 성공하면 바로 코드 입력 화면으로 간다 (보냄 안내는 그 화면 위쪽에 보여 준다)
export const PasswordResetRequestScreen: React.FC = () => {
  const navigation = useNavigation();
  const route = useRoute<{ email?: string } | undefined>();
  const submitting = useRef(false);

  // 로그인 화면에 입력해 둔 이메일이 있으면 채워 두고 바로 검사 결과를 보여 준다
  const initialEmail = route.params?.email ?? '';
  const [email, setEmail] = useState(initialEmail);
  const [touched, setTouched] = useState(Boolean(initialEmail));
  const [isLoading, setIsLoading] = useState(false);
  const [emailServerError, setEmailServerError] = useState('');
  const [errorMessage, setErrorMessage] = useState('');
  const [tooMany, setTooMany] = useState(false);

  const emailError = validateEmail(email);
  const shownEmailError = emailServerError || (touched ? emailError : '');

  const handleEmailChange = (value: string) => {
    setEmail(value);
    setEmailServerError('');
    setErrorMessage('');
    setTooMany(false);
    if (!touched) setTouched(true);
  };

  const goToCodeEntry = () => navigation.navigate('PasswordResetConfirm', { email: email.trim() });

  const handleSubmit = async () => {
    if (submitting.current) return;
    if (emailError) {
      setTouched(true);
      return;
    }
    submitting.current = true;
    setIsLoading(true);
    setEmailServerError('');
    setErrorMessage('');
    setTooMany(false);
    try {
      await authService.requestPasswordReset(email);
      goToCodeEntry();
    } catch (error) {
      const failure = describeResetRequestError(error);
      setEmailServerError(failure.emailError);
      setErrorMessage(failure.message);
      setTooMany(failure.tooMany);
    } finally {
      submitting.current = false;
      setIsLoading(false);
    }
  };

  return (
    <KeyboardScreen style={styles.container} testID="password-reset-request-screen">
      <AppHeader title="비밀번호 찾기" onBack={() => navigation.goBack()} />

      <ScrollView
        contentContainerStyle={styles.scrollContent}
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="on-drag"
      >
        <Text style={styles.introTitle} accessibilityRole="header">비밀번호를 잊으셨나요?</Text>
        <Text style={styles.introSubtitle}>
          가입한 이메일을 입력하면 비밀번호를 다시 설정할 수 있는 6자리 인증 코드를 보내 드려요.
        </Text>

        <Text style={styles.inputLabel}>이메일 주소</Text>
        <View style={[styles.inputWrapper, shownEmailError ? styles.inputWrapperError : null]}>
          <Icon name="mail" size={18} color={colors.textSecondary} />
          <TextInput
            style={styles.textInput}
            placeholder="user@example.com"
            placeholderTextColor={colors.textMuted}
            value={email}
            onChangeText={handleEmailChange}
            keyboardType="email-address"
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="email"
            maxLength={AUTH_LIMITS.emailMax}
            returnKeyType="send"
            onSubmitEditing={handleSubmit}
            editable={!isLoading}
            accessibilityLabel="이메일 입력"
          />
        </View>
        <FieldError message={shownEmailError} />

        <FieldError message={errorMessage} />
        {tooMany && (
          <TouchableOpacity
            style={styles.linkButton}
            onPress={goToCodeEntry}
            accessibilityRole="button"
            disabled={isLoading}
          >
            <Text style={styles.linkTextStrong}>이미 받은 코드 입력하기</Text>
          </TouchableOpacity>
        )}

        <PrimaryButton
          title="인증 코드 받기"
          onPress={handleSubmit}
          isLoading={isLoading}
          disabled={Boolean(emailError)}
          size="lg"
          style={styles.submitBtn}
        />

        <TouchableOpacity
          style={styles.linkButton}
          onPress={() => navigation.goBack()}
          accessibilityRole="button"
          disabled={isLoading}
        >
          <Text style={styles.linkText}>로그인으로 돌아가기</Text>
        </TouchableOpacity>
      </ScrollView>
    </KeyboardScreen>
  );
};
