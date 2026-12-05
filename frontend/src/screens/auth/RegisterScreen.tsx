import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import React, { useRef, useState } from 'react';
import {
  View,
  TextInput,
  StyleSheet,
  TouchableOpacity,
  ScrollView,
  Linking,
} from 'react-native';
import { useApp } from '../../state/AppContext';
import { useNavigation } from '../../navigation/NavigationContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Icon } from '../../components/common/Icon';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { FieldError } from '../../components/common/FieldError';
import { AppHeader } from '../../components/common/AppHeader';
import { BirthdayPickerDialog } from '../../components/common/BirthdayPickerDialog';
import { REGISTRATION_TERMS } from '../../services/apiConfig';
import { ApiError } from '../../services/apiClient';
import {
  AUTH_LIMITS,
  validateAgreements,
  validateBirthday,
  validateEmail,
  validateNickname,
  validatePasswordConfirm,
  validateSignupPassword,
} from '../../utils/authValidation';
import { parseDate } from '../../utils/birthdayCalendar';

// 칸 아래 오류는 그 칸에 한 번이라도 입력한 뒤부터 보여 준다 (S15P31C109-300)
type Field = 'name' | 'email' | 'password' | 'passwordConfirm';

export const RegisterScreen: React.FC = () => {
  const { register } = useApp();
  const navigation = useNavigation();

  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [passwordConfirm, setPasswordConfirm] = useState('');
  // 비밀번호 보기/숨기기는 두 칸을 따로 켜고 끈다 (S15P31C109-352)
  const [showPassword, setShowPassword] = useState(false);
  const [showPasswordConfirm, setShowPasswordConfirm] = useState(false);
  const [birthday, setBirthday] = useState('');
  const [showBirthdayPicker, setShowBirthdayPicker] = useState(false);
  const [agreements, setAgreements] = useState([false, false]);
  const submitting = useRef(false);
  const termsReady = REGISTRATION_TERMS.every((term) => /^https?:\/\//i.test(term.url) && !!term.version.trim() && term.version.length <= 20);
  const [isLoading, setIsLoading] = useState(false);
  // 칸에 묶이지 않는 오류(약관 열기 실패, 그 밖의 서버 오류)는 버튼 위에 보여 준다
  const [errorMessage, setErrorMessage] = useState('');
  const [touched, setTouched] = useState<Record<Field, boolean>>({
    name: false, email: false, password: false, passwordConfirm: false,
  });
  // 서버가 칸 값을 거부한 경우 그 칸 아래에 보여 준다. 그 칸을 다시 고치면 지운다
  // 이메일: EMAIL_ALREADY_EXISTS / 닉네임: NICKNAME_ALREADY_EXISTS·NICKNAME_NOT_ALLOWED(가드레일 차단, 303)
  const [emailServerError, setEmailServerError] = useState('');
  const [nicknameServerError, setNicknameServerError] = useState('');

  const touch = (field: Field) => setTouched((previous) => previous[field] ? previous : { ...previous, [field]: true });

  const handleNameChange = (value: string) => {
    setName(value);
    touch('name');
    setNicknameServerError('');
  };
  const handleEmailChange = (value: string) => {
    setEmail(value);
    touch('email');
    setEmailServerError('');
  };
  const handlePasswordChange = (value: string) => {
    setPassword(value);
    touch('password');
  };
  const handlePasswordConfirmChange = (value: string) => {
    setPasswordConfirm(value);
    touch('passwordConfirm');
  };

  // 규칙 검사 결과. 버튼 활성화는 입력 여부와 상관없이 이 값으로 정한다
  const errors = {
    name: validateNickname(name),
    email: validateEmail(email),
    password: validateSignupPassword(password),
    passwordConfirm: validatePasswordConfirm(password, passwordConfirm),
    birthday: validateBirthday(birthday),
    agreements: validateAgreements(agreements),
  };
  const formValid = Object.values(errors).every((message) => !message);
  // 칸 아래에 보여 줄 문구: 입력한 칸의 규칙 오류가 먼저, 규칙이 맞으면 서버 오류
  const shown = {
    name: (touched.name && errors.name) || nicknameServerError,
    email: (touched.email && errors.email) || emailServerError,
    password: touched.password ? errors.password : '',
    passwordConfirm: touched.passwordConfirm ? errors.passwordConfirm : '',
  };

  // 생일은 앱 테마의 생일 고르기 창으로 고른다 (S15P31C109-352). 범위(1900-01-01 ~ 어제)는 창이 서버 규칙대로 막는다
  const selectedBirthday = parseDate(birthday);

  const handleBirthdaySelect = (value: string) => {
    setBirthday(value);
    setShowBirthdayPicker(false);
  };

  const toggleAgreement = (index: number) =>
    setAgreements((previous) => previous.map((value, i) => i === index ? !value : value));

  const handleRegister = async () => {
    // 버튼은 모든 칸이 맞을 때만 켜지지만, 혹시 눌리면 모든 칸의 오류를 보여 주고 멈춘다
    if (submitting.current) return;
    if (!termsReady || !formValid) {
      setTouched({ name: true, email: true, password: true, passwordConfirm: true });
      return;
    }

    setErrorMessage('');
    setEmailServerError('');
    setNicknameServerError('');
    setIsLoading(true);
    submitting.current = true;

    try {
      await register(email.trim(), password, name.trim(), { birthday,
        agreements: REGISTRATION_TERMS.map((term, index) => ({ termsType: term.termsType, version: term.version, agreed: agreements[index] })) });
    } catch (err: any) {
      if (err instanceof ApiError && err.code === 'EMAIL_ALREADY_EXISTS') {
        setEmailServerError(err.message);
        return;
      }
      if (err instanceof ApiError && (err.code === 'NICKNAME_ALREADY_EXISTS' || err.code === 'NICKNAME_NOT_ALLOWED')) {
        setNicknameServerError(err.message);
        return;
      }
      setErrorMessage(err?.message || '회원가입에 실패했습니다.');
    } finally {
      submitting.current = false;
      setIsLoading(false);
    }
  };

  return (
    <KeyboardScreen
      style={styles.container}
    >
      <AppHeader
        title="회원가입"
        onBack={() => navigation.goBack()}
      />

      <ScrollView
        contentContainerStyle={styles.scrollContent}
        keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag"
      >
        <Text style={styles.introTitle}>피치톡에 오신 것을 환영해요 </Text>
        <Text style={styles.introSubtitle}>
          피치걸스와 소통할 대화명과 계정 정보를 설정해주세요.
        </Text>

        <View style={styles.formContainer}>
          <Text style={styles.inputLabel}>대화명 (닉네임)</Text>
          <View style={[styles.inputWrapper, shown.name ? styles.inputWrapperError : null]}>
            <Icon name="user" size={18} color={colors.textSecondary} />
            <TextInput
              style={styles.textInput}
              placeholder="예: USER"
              placeholderTextColor={colors.textMuted}
              value={name}
              onChangeText={handleNameChange}
              maxLength={AUTH_LIMITS.nicknameMax}
              accessibilityLabel="닉네임 입력"
            />
          </View>
          <FieldError message={shown.name} />

          <Text style={styles.inputLabel}>이메일 주소</Text>
          <View style={[styles.inputWrapper, shown.email ? styles.inputWrapperError : null]}>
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
              maxLength={AUTH_LIMITS.emailMax}
              accessibilityLabel="이메일 입력"
            />
          </View>
          <FieldError message={shown.email} />

          <Text style={styles.inputLabel}>비밀번호 (영문·숫자 포함 8~64자)</Text>
          <View style={[styles.inputWrapper, shown.password ? styles.inputWrapperError : null]}>
            <Icon name="lock" size={18} color={colors.textSecondary} />
            <TextInput
              style={styles.textInput}
              placeholder="비밀번호"
              placeholderTextColor={colors.textMuted}
              value={password}
              onChangeText={handlePasswordChange}
              secureTextEntry={!showPassword}
              autoCapitalize="none"
              autoCorrect={false}
              maxLength={AUTH_LIMITS.passwordMax}
              accessibilityLabel="비밀번호 입력"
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

          <Text style={styles.inputLabel}>비밀번호 확인</Text>
          <View style={[styles.inputWrapper, shown.passwordConfirm ? styles.inputWrapperError : null]}>
            <Icon name="check" size={18} color={colors.textSecondary} />
            <TextInput
              style={styles.textInput}
              placeholder="비밀번호 다시 입력"
              placeholderTextColor={colors.textMuted}
              value={passwordConfirm}
              onChangeText={handlePasswordConfirmChange}
              secureTextEntry={!showPasswordConfirm}
              autoCapitalize="none"
              autoCorrect={false}
              maxLength={AUTH_LIMITS.passwordMax}
              accessibilityLabel="비밀번호 확인 입력"
            />
            <TouchableOpacity
              onPress={() => setShowPasswordConfirm((previous) => !previous)}
              style={styles.eyeButton}
              accessibilityRole="button"
              accessibilityLabel={showPasswordConfirm ? '비밀번호 확인 숨기기' : '비밀번호 확인 보기'}
              disabled={isLoading}
            >
              <Icon name={showPasswordConfirm ? 'eye-off' : 'eye'} size={22} color={colors.textMuted} />
            </TouchableOpacity>
          </View>
          <FieldError message={shown.passwordConfirm} />

          <Text style={styles.inputLabel}>생일</Text>
          <TouchableOpacity
            style={styles.inputWrapper}
            accessibilityRole="button"
            accessibilityLabel={selectedBirthday ? `생일 ${birthday}, 눌러서 변경` : '생일 선택'}
            disabled={isLoading}
            onPress={() => setShowBirthdayPicker(true)}
          >
            <Icon name="calendar" size={18} color={colors.textSecondary} />
            <Text style={[styles.dateText, !selectedBirthday && styles.datePlaceholder]}>
              {selectedBirthday
                ? `${selectedBirthday.year}년 ${selectedBirthday.month}월 ${selectedBirthday.day}일`
                : '생일을 선택해주세요'}
            </Text>
            <Icon name="chevron-down" size={18} color={colors.textMuted} />
          </TouchableOpacity>
          <BirthdayPickerDialog
            visible={showBirthdayPicker}
            value={birthday}
            onSelect={handleBirthdaySelect}
            onCancel={() => setShowBirthdayPicker(false)}
          />

          <Text style={styles.inputLabel}>약관 동의</Text>
          {REGISTRATION_TERMS.map((term, index) => {
            const checked = agreements[index];
            return (
              <View key={term.termsType} style={styles.termsRow}>
                <TouchableOpacity
                  style={styles.termsCheck}
                  accessibilityRole="checkbox"
                  accessibilityState={{ checked, disabled: !termsReady || isLoading }}
                  accessibilityLabel={`${term.label} 필수 동의`}
                  disabled={!termsReady || isLoading}
                  hitSlop={{ top: 8, bottom: 8 }}
                  onPress={() => toggleAgreement(index)}
                >
                  <View style={[styles.checkbox, checked && styles.checkboxChecked, !termsReady && styles.checkboxDisabled]}>
                    {checked && <Icon name="check" size={14} color={colors.white} strokeWidth={3} />}
                  </View>
                  <Text style={styles.termsLabel}>
                    {term.label} 동의 <Text style={styles.termsRequired}>(필수)</Text>
                  </Text>
                </TouchableOpacity>
                <TouchableOpacity
                  disabled={!termsReady && term.termsType !== 'PRIVACY_POLICY'}
                  hitSlop={{ top: 8, bottom: 8, left: 8 }}
                  onPress={() => {
                    if (term.termsType === 'PRIVACY_POLICY' && !/^https?:\/\//i.test(term.url)) {
                      navigation.navigate('PrivacyPolicy');
                      return;
                    }
                    void Linking.openURL(term.url).catch(() => setErrorMessage('약관을 열지 못했습니다.'));
                  }}
                >
                  <Text style={styles.termsLink}>내용 보기</Text>
                </TouchableOpacity>
              </View>
            );
          })}
          {!termsReady && <Text style={styles.errorText}>회원가입 약관을 준비하고 있습니다.</Text>}
          <FieldError message={errorMessage} />

          <PrimaryButton
            title="회원가입 완료"
            onPress={handleRegister}
            isLoading={isLoading}
            disabled={!termsReady || !formValid}
            size="lg"
            style={styles.submitBtn}
          />

          <TouchableOpacity
            style={styles.backToLogin}
            onPress={() => navigation.goBack()}
          >
            <Text style={styles.backToLoginText}>이미 계정이 있으신가요? 로그인</Text>
          </TouchableOpacity>
        </View>
      </ScrollView>
    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.background,
  },
  scrollContent: {
    paddingHorizontal: spacing.xxl,
    paddingVertical: spacing.xl,
    paddingTop: spacing.sm,
  },
  introTitle: {
    fontSize: fontSize.heading,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  introSubtitle: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginTop: spacing.xs,
    marginBottom: spacing.lg,
  },
  formContainer: {
    width: '100%',
  },
  inputLabel: {
    fontSize: fontSize.xs,
    fontWeight: fontWeight.semibold,
    color: colors.textSecondary,
    marginBottom: 6,
    marginTop: spacing.md,
  },
  inputWrapper: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: colors.backgroundSecondary,
    borderRadius: 14,
    paddingHorizontal: spacing.md,
    height: 50,
    borderWidth: 1,
    borderColor: colors.borderLight,
  },
  inputWrapperError: {
    borderColor: colors.error,
  },
  textInput: {
    flex: 1,
    fontSize: fontSize.base,
    color: colors.textPrimary,
    marginLeft: spacing.sm,
  },
  // 눈 아이콘은 누르기 쉽게 44×44로 두고, 칸 오른쪽 여백만큼 당겨 끝에 맞춘다 (로그인 화면과 같은 크기)
  eyeButton: {
    minWidth: 44,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
    marginRight: -spacing.sm,
  },
  dateText: {
    flex: 1,
    fontSize: fontSize.base,
    color: colors.textPrimary,
    marginLeft: spacing.sm,
  },
  datePlaceholder: {
    color: colors.textMuted,
  },
  termsRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingVertical: spacing.sm,
  },
  termsCheck: {
    flexDirection: 'row',
    alignItems: 'center',
    flex: 1,
  },
  checkbox: {
    width: 22,
    height: 22,
    borderRadius: 6,
    borderWidth: 1.5,
    borderColor: colors.borderDark,
    backgroundColor: colors.white,
    alignItems: 'center',
    justifyContent: 'center',
  },
  checkboxChecked: {
    backgroundColor: colors.peachPrimary,
    borderColor: colors.peachPrimary,
  },
  checkboxDisabled: {
    backgroundColor: colors.backgroundTertiary,
    borderColor: colors.borderMedium,
  },
  termsLabel: {
    fontSize: fontSize.sm,
    color: colors.textPrimary,
    marginLeft: spacing.sm,
  },
  termsRequired: {
    color: colors.peachPrimary,
    fontWeight: fontWeight.semibold,
  },
  termsLink: {
    fontSize: fontSize.xs,
    color: colors.textSecondary,
    textDecorationLine: 'underline',
  },
  errorText: {
    color: colors.error,
    fontSize: fontSize.xs,
    marginLeft: 4,
  },
  submitBtn: {
    marginTop: spacing.xl,
  },
  backToLogin: {
    alignItems: 'center',
    marginTop: spacing.lg,
    paddingVertical: spacing.sm,
  },
  backToLoginText: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    fontWeight: fontWeight.medium,
  },
});

export default RegisterScreen;
