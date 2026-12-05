import { ApiError } from '../services/apiClient';

// 비밀번호 재설정 API 오류를 화면에 보여 줄 문구로 바꾼다 (S15P31C109-344)
// 서버 문구가 있으면 그대로 쓰고(서버 ErrorCode와 같은 문구), 없을 때만 앱 기본 문구를 쓴다

const DEFAULT_REQUEST_FAILED = '인증 코드를 보내지 못했어요. 잠시 후 다시 시도해 주세요.';
const DEFAULT_TOO_MANY = '잠시 후 다시 요청해 주세요.';
const DEFAULT_RESET_FAILED = '비밀번호를 바꾸지 못했어요. 잠시 후 다시 시도해 주세요.';
const DEFAULT_INVALID_CODE = '인증 코드가 올바르지 않거나 만료되었어요. 코드를 다시 요청해 주세요.';

// 같은 이메일로 코드를 다시 받을 수 있는 간격 (서버 peachtalk.password-reset.resend-interval과 같다)
export const RESEND_INTERVAL_SECONDS = 60;

export interface ResetRequestFailure {
  // 이메일 칸 아래에 보여 줄 오류 (형식 오류)
  emailError: string;
  // 버튼 위에 보여 줄 오류 (요청 제한·서버·네트워크)
  message: string;
  // 60초 안에 다시 요청했거나 하루 5번을 넘음. 이미 받은 코드가 있을 수 있어 코드 입력 화면으로 갈 수 있게 한다
  tooMany: boolean;
}

// AUTH-8 코드 요청 실패
export function describeResetRequestError(error: unknown): ResetRequestFailure {
  if (error instanceof ApiError) {
    if (error.code === 'PASSWORD_RESET_TOO_MANY_REQUESTS') {
      return { emailError: '', message: error.message || DEFAULT_TOO_MANY, tooMany: true };
    }
    if (error.code === 'VALIDATION_FAILED') {
      return { emailError: error.message, message: '', tooMany: false };
    }
    return { emailError: '', message: error.message || DEFAULT_REQUEST_FAILED, tooMany: false };
  }
  return { emailError: '', message: DEFAULT_REQUEST_FAILED, tooMany: false };
}

export interface ResetConfirmFailure {
  // 인증 코드 칸 아래 오류 (코드가 틀림·만료·이미 씀·5번 틀림, 코드 형식 오류)
  codeError: string;
  // 새 비밀번호 칸 아래 오류 (비밀번호 형식 오류)
  passwordError: string;
  // 버튼 위 오류 (서버·네트워크 등)
  message: string;
  // 이 코드로는 더 시도할 수 없음 → "코드 다시 받기"를 안내한다
  needNewCode: boolean;
}

// AUTH-9 비밀번호 재설정 실패
// VALIDATION_FAILED는 서버가 첫 번째로 틀린 칸의 문구만 주므로 문구로 칸을 고른다 (서버 PasswordResetConfirmRequest 문구)
export function describeResetConfirmError(error: unknown): ResetConfirmFailure {
  const none = { codeError: '', passwordError: '', message: '', needNewCode: false };
  if (error instanceof ApiError) {
    if (error.code === 'INVALID_RESET_CODE') {
      return { ...none, codeError: error.message || DEFAULT_INVALID_CODE, needNewCode: true };
    }
    if (error.code === 'VALIDATION_FAILED' && error.message) {
      if (error.message.includes('인증 코드')) return { ...none, codeError: error.message };
      if (error.message.includes('비밀번호')) return { ...none, passwordError: error.message };
      return { ...none, message: error.message };
    }
    return { ...none, message: error.message || DEFAULT_RESET_FAILED };
  }
  return { ...none, message: DEFAULT_RESET_FAILED };
}
