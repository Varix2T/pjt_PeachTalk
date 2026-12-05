// 비밀번호 재설정 화면의 오류 문구 (S15P31C109-344)
// 서버 오류 코드(AUTH-8·AUTH-9)를 화면의 어느 칸에 어떤 문구로 보여 줄지 확인한다
const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices } = require('./helpers/loadServices.cjs');

function load() {
  const h = createServices();
  return {
    errors: h.load('src/utils/passwordResetErrors.ts'),
    ApiError: h.load('src/services/apiClient.ts').ApiError,
  };
}

test('코드 요청 429: 서버 문구를 버튼 위에 보이고 코드 입력으로 갈 수 있게 한다', () => {
  const { errors, ApiError } = load();
  const failure = errors.describeResetRequestError(
    new ApiError('PASSWORD_RESET_TOO_MANY_REQUESTS', '잠시 후 다시 요청해 주세요.', 429));

  assert.deepEqual({ ...failure }, { emailError: '', message: '잠시 후 다시 요청해 주세요.', tooMany: true });
});

test('코드 요청 400 형식 오류: 서버 문구를 이메일 칸 아래에 보인다', () => {
  const { errors, ApiError } = load();
  const failure = errors.describeResetRequestError(
    new ApiError('VALIDATION_FAILED', '이메일 형식이 올바르지 않습니다.', 400));

  assert.deepEqual({ ...failure }, { emailError: '이메일 형식이 올바르지 않습니다.', message: '', tooMany: false });
});

test('코드 요청 그 밖의 실패: 서버·네트워크 문구를 버튼 위에 보인다', () => {
  const { errors, ApiError } = load();

  const unavailable = errors.describeResetRequestError(new ApiError('SERVICE_UNAVAILABLE', '잠시 후 다시 시도해 주세요.', 503));
  assert.equal(unavailable.message, '잠시 후 다시 시도해 주세요.');
  assert.equal(unavailable.tooMany, false);

  const network = errors.describeResetRequestError(new ApiError('NETWORK_ERROR', '서버에 연결하지 못했습니다. 연결 상태를 확인해주세요.'));
  assert.equal(network.message, '서버에 연결하지 못했습니다. 연결 상태를 확인해주세요.');

  const unknown = errors.describeResetRequestError(new Error('boom'));
  assert.equal(unknown.message, '인증 코드를 보내지 못했어요. 잠시 후 다시 시도해 주세요.');
  assert.equal(unknown.emailError, '');
});

test('재설정 400 INVALID_RESET_CODE: 코드 칸 아래에 보이고 코드 다시 받기를 안내한다', () => {
  const { errors, ApiError } = load();
  const message = '인증 코드가 올바르지 않거나 만료되었어요. 코드를 다시 요청해 주세요.';
  const failure = errors.describeResetConfirmError(new ApiError('INVALID_RESET_CODE', message, 400));

  assert.deepEqual({ ...failure }, { codeError: message, passwordError: '', message: '', needNewCode: true });
});

test('재설정 400 형식 오류: 문구에 맞는 칸 아래에 보이고 코드는 그대로 쓸 수 있다', () => {
  const { errors, ApiError } = load();

  const password = errors.describeResetConfirmError(
    new ApiError('VALIDATION_FAILED', '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.', 400));
  assert.equal(password.passwordError, '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.');
  assert.equal(password.codeError, '');
  assert.equal(password.needNewCode, false);

  const code = errors.describeResetConfirmError(
    new ApiError('VALIDATION_FAILED', '인증 코드는 숫자 6자리로 입력해 주세요.', 400));
  assert.equal(code.codeError, '인증 코드는 숫자 6자리로 입력해 주세요.');
  assert.equal(code.needNewCode, false);

  const email = errors.describeResetConfirmError(new ApiError('VALIDATION_FAILED', '이메일 형식이 올바르지 않습니다.', 400));
  assert.equal(email.message, '이메일 형식이 올바르지 않습니다.');
});

test('재설정 그 밖의 실패: 버튼 위에 보인다', () => {
  const { errors, ApiError } = load();

  assert.equal(errors.describeResetConfirmError(new ApiError('SERVICE_UNAVAILABLE', '잠시 후 다시 시도해 주세요.', 503)).message,
    '잠시 후 다시 시도해 주세요.');
  assert.equal(errors.describeResetConfirmError(new Error('boom')).message,
    '비밀번호를 바꾸지 못했어요. 잠시 후 다시 시도해 주세요.');
  assert.equal(errors.RESEND_INTERVAL_SECONDS, 60);
});
