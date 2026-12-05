// 회원가입·로그인·프로필 편집 입력 검증 규칙 (S15P31C109-300)
// 서버 규칙(SignupRequest·LoginRequest·UpdateMemberRequest·AuthService)과 같은 기준·같은 문구를 쓴다.
// 각 함수는 맞으면 빈 문자열, 틀리면 칸 아래에 보여 줄 오류 문구를 돌려준다.

export const AUTH_LIMITS = {
  emailMax: 100,
  passwordMin: 8,
  passwordMax: 64,
  nicknameMin: 2,
  nicknameMax: 12,
  statusMessageMax: 60,
} as const;

// 생일 하한. 서버 AuthService.MIN_BIRTHDAY·DB 제약과 같다
export const BIRTHDAY_MIN_DATE = '1900-01-01';

// ===== 이메일: 서버 @Email(Hibernate Validator 9.1 AbstractEmailValidator·DomainNameUtil)과 같은 기준 =====
// 점이 없는 a@b도 통과한다 (서버와 같음). 마지막 @를 기준으로 앞(로컬)·뒤(도메인)를 나눠 따로 검사한다.
// u 플래그: Java처럼 글자 단위(코드 포인트)로 맞춘다. 이모지처럼 ￿를 넘는 글자는 허용 범위 밖이다
const LOCAL_ATOM = "[a-z0-9!#$%&'*+/=?^_`{|}~\\u0080-\\uffff-]";
const LOCAL_QUOTED_ATOM = "(?:[a-z0-9!#$%&'*.(),<>\\[\\]:;  @+/=?^_`{|}~\\u0080-\\uffff-]|\\\\\\\\|\\\\\")";
const LOCAL_WORD = `(?:${LOCAL_ATOM}+|"${LOCAL_QUOTED_ATOM}+")`;
const LOCAL_PART = new RegExp(`^${LOCAL_WORD}(?:\\.${LOCAL_WORD})*$`, 'iu');

const DOMAIN_CHAR = "[a-z\\u0080-\\uffff0-9!#$%&'*+/=?^_`{|}~]";
const DOMAIN_LABEL = `${DOMAIN_CHAR}+(?:-+${DOMAIN_CHAR}+)*`;
const DOMAIN_NAME = `${DOMAIN_LABEL}(?:\\.${DOMAIN_LABEL})*`;
const IPV4 = '[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}';
const IPV6 = '(?:(?:[0-9a-fA-F]{1,4}:){7,7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}:){1,7}:|(?:[0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}:){1,5}(?::[0-9a-fA-F]{1,4}){1,2}|(?:[0-9a-fA-F]{1,4}:){1,4}(?::[0-9a-fA-F]{1,4}){1,3}|(?:[0-9a-fA-F]{1,4}:){1,3}(?::[0-9a-fA-F]{1,4}){1,4}|(?:[0-9a-fA-F]{1,4}:){1,2}(?::[0-9a-fA-F]{1,4}){1,5}|[0-9a-fA-F]{1,4}:(?:(?::[0-9a-fA-F]{1,4}){1,6})|:(?:(?::[0-9a-fA-F]{1,4}){1,7}|:)|fe80:(?::[0-9a-fA-F]{0,4}){0,4}%[0-9a-zA-Z]{1,}|::(?:ffff(:0{1,4}){0,1}:){0,1}(?:(?:25[0-5]|(?:2[0-4]|1{0,1}[0-9]){0,1}[0-9])\\.){3,3}(?:25[0-5]|(?:2[0-4]|1{0,1}[0-9]){0,1}[0-9])|(?:[0-9a-fA-F]{1,4}:){1,4}:(?:(?:25[0-5]|(?:2[0-4]|1{0,1}[0-9]){0,1}[0-9])\\.){3,3}(?:25[0-5]|(?:2[0-4]|1{0,1}[0-9]){0,1}[0-9]))';
const DOMAIN_PART = new RegExp(`^(?:${DOMAIN_NAME}|\\[${IPV4}\\]|\\[IPv6:${IPV6}\\])$`, 'iu');

const MAX_LOCAL_PART_LENGTH = 64;
const MAX_DOMAIN_LABEL_LENGTH = 63;
const MAX_DOMAIN_LENGTH = 255;

export function isEmailFormat(value: string): boolean {
  const at = value.lastIndexOf('@');
  if (at < 0) return false;
  const local = value.slice(0, at);
  const domain = value.slice(at + 1);
  if (local.length > MAX_LOCAL_PART_LENGTH || !LOCAL_PART.test(local)) return false;
  // 서버는 끝의 점을 따로 막는다 (도메인 변환이 끝의 점을 지워 버리기 때문)
  if (domain.endsWith('.') || !DOMAIN_PART.test(domain)) return false;
  // 서버는 도메인을 IDN.toASCII로 바꿔 길이를 본다. 영문 도메인은 그대로 같다.
  // 한글 같은 비영문 도메인은 변환 길이를 앱에서 계산하지 않는다 (드문 경우라 서버 400에 맡긴다)
  if (/^[\x00-\x7F]*$/.test(domain) && !domain.startsWith('[')) {
    if (domain.length > MAX_DOMAIN_LENGTH) return false;
    if (domain.split('.').some((label) => label.length > MAX_DOMAIN_LABEL_LENGTH)) return false;
  }
  return true;
}

// 앱은 앞뒤 공백을 지운 이메일을 보낸다. 같은 값으로 검사한다
export function validateEmail(value: string): string {
  const email = value.trim();
  if (!email) return '이메일을 입력해 주세요.';
  if (email.length > AUTH_LIMITS.emailMax) return '이메일은 100자 이하로 입력해 주세요.';
  if (!isEmailFormat(email)) return '이메일 형식이 올바르지 않습니다.';
  return '';
}

// ===== 비밀번호 =====
// 서버 정규식 ^(?=.*[A-Za-z])(?=.*\d)\S{8,64}$ 를 Java 의미 그대로 옮긴다.
// JavaScript의 \s·.은 Java보다 넓은 글자를 포함해서(예: 전각 공백) 글자 목록을 직접 적는다
const JAVA_NOT_SPACE = '[^ \\t\\n\\x0B\\f\\r]';
const JAVA_DOT = '[^\\n\\r\\u0085\\u2028\\u2029]';
const SIGNUP_PASSWORD = new RegExp(`^(?=${JAVA_DOT}*[A-Za-z])(?=${JAVA_DOT}*[0-9])${JAVA_NOT_SPACE}{8,64}$`);

// 가입용: 서버 비밀번호 정책 (S15P31C109-91)
export function validateSignupPassword(value: string): string {
  if (!value.trim()) return '비밀번호를 입력해 주세요.';
  if (!SIGNUP_PASSWORD.test(value)) return '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.';
  return '';
}

// 로그인용: 서버는 비어 있는지만 본다 (예전 정책으로 만든 비밀번호도 로그인할 수 있게)
export function validateLoginPassword(value: string): string {
  return value.trim() ? '' : '비밀번호를 입력해 주세요.';
}

// 앱에만 있는 확인 칸
export function validatePasswordConfirm(password: string, confirm: string): string {
  if (!confirm) return '비밀번호를 한 번 더 입력해 주세요.';
  return password === confirm ? '' : '비밀번호가 일치하지 않습니다.';
}

// ===== 비밀번호 재설정 인증 코드 (S15P31C109-344) =====
// 서버 PasswordResetConfirmRequest: @NotBlank + ^\d{6}$ (Java \d는 0~9만. 전각 숫자 등은 통과하지 않는다)
// 앱은 앞뒤 공백을 지운 코드를 보낸다. 같은 값으로 검사한다
export const RESET_CODE_LENGTH = 6;
const RESET_CODE = /^[0-9]{6}$/;

export function validateResetCode(value: string): string {
  const code = value.trim();
  if (!code) return '인증 코드를 입력해 주세요.';
  if (!RESET_CODE.test(code)) return '인증 코드는 숫자 6자리로 입력해 주세요.';
  return '';
}

// ===== 닉네임·상태 메시지 =====
// 앱은 앞뒤 공백을 지운 닉네임을 보낸다. 같은 값으로 2~12자를 센다 (서버와 같은 UTF-16 길이)
export function validateNickname(value: string): string {
  const nickname = value.trim();
  if (!nickname) return '닉네임을 입력해 주세요.';
  if (nickname.length < AUTH_LIMITS.nicknameMin || nickname.length > AUTH_LIMITS.nicknameMax) {
    return '닉네임은 2~12자로 입력해 주세요.';
  }
  return '';
}

export function validateStatusMessage(value: string): string {
  return value.trim().length > AUTH_LIMITS.statusMessageMax ? '상태 메시지는 60자 이하로 입력해 주세요.' : '';
}

// ===== 생일·약관 =====
// 기기 날짜 기준 YYYY-MM-DD. 문자열 비교로 날짜 순서를 판단한다 (같은 형식이라 가능)
export function toDateString(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

export function validateBirthday(value: string, today: Date = new Date()): string {
  if (!value) return '생일을 입력해 주세요.';
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return '생일을 다시 확인해 주세요.';
  if (value >= toDateString(today)) return '생일은 오늘 이전 날짜로 입력해 주세요.';
  if (value < BIRTHDAY_MIN_DATE) return '생일을 다시 확인해 주세요.';
  return '';
}

export function validateAgreements(agreed: readonly boolean[]): string {
  return agreed.length > 0 && agreed.every(Boolean) ? '' : '필수 약관에 모두 동의해 주세요.';
}
