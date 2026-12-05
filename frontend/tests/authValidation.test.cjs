// 회원가입·로그인·프로필 입력 검증 규칙 테스트 (S15P31C109-300)
// 서버(SignupRequest·LoginRequest·AuthService·Hibernate @Email)와 같은 결과가 나오는지 경계값으로 확인한다
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');

function load(relative) {
  const source = fs.readFileSync(path.join(__dirname, '..', relative), 'utf8');
  const js = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', js)(() => {
    throw new Error('authValidation은 다른 모듈을 쓰지 않는다');
  }, module, module.exports);
  return module.exports;
}

const v = load('src/utils/authValidation.ts');
const repeat = (ch, n) => ch.repeat(n);

// 이메일 예시. 서버 Hibernate Validator 9.1.3 EmailValidator로 같은 결과인지 대조했다 (2026-11-09)
// 빈 문자열은 서버 @Email이 통과시키고 @NotBlank가 막는다. 앱은 형식 검사에서 바로 거부한다
// email-cases:start
const EMAIL_CASES = {
  valid: [
    'user@example.com',
    'USER@EXAMPLE.COM',
    'first.last+tag@sub.example.co.kr',
    'a@b',
    'a@b-c',
    'a@b--c.d',
    'a_b-c@x.io',
    "!#$%&'*+/=?^_`{|}~-@x.com",
    'a@b_c!.com?', // 서버는 도메인에도 일부 특수문자를 허용한다
    '"quoted name"@b',
    '"a@b"@c',
    '"a\\"b"@c',
    'a@[127.0.0.1]',
    'a@[999.1.1.1]',
    'a@[IPv6:::1]',
    'a@[IPv6:2001:db8::1]',
    '한글@도메인.한국',
    'name@도메인.com',
    `${repeat('a', 64)}@b`,
    `a@${repeat('b', 63)}.com`,
    `a@${[repeat('b', 63), repeat('c', 63), repeat('d', 63), repeat('e', 63)].join('.')}`,
  ],
  invalid: [
    '',
    'plain',
    'a@',
    '@b',
    'a b@c',
    'a@b c',
    'a@b.',
    'a.@b',
    '.a@b',
    'a..b@c',
    'a@b..c',
    'a@.b',
    'a@-b',
    'a@b-',
    'a@b@c',
    '😀@b',
    'a@😀',
    '"unclosed@b',
    'a@[127.0.0.1',
    'a@[1.2.3]',
    'a@[IPv6:zz::1]',
    `${repeat('a', 65)}@b`,
    `a@${repeat('b', 64)}.com`,
    `a@${[repeat('b', 63), repeat('c', 63), repeat('d', 63), repeat('e', 63), 'f'].join('.')}`,
  ],
};
// email-cases:end

test('이메일 형식: 서버 @Email이 받는 값은 통과한다', () => {
  for (const email of EMAIL_CASES.valid) {
    assert.equal(v.isEmailFormat(email), true, email);
  }
});

test('이메일 형식: 서버 @Email이 거부하는 값은 막는다', () => {
  for (const email of EMAIL_CASES.invalid) {
    assert.equal(v.isEmailFormat(email), false, email);
  }
});

test('이메일 검사: 빈 칸·100자 경계·앞뒤 공백', () => {
  assert.equal(v.validateEmail(''), '이메일을 입력해 주세요.');
  assert.equal(v.validateEmail('   '), '이메일을 입력해 주세요.');
  assert.equal(v.validateEmail('  user@example.com  '), '');
  // 100자는 통과, 101자는 길이 오류 (로컬 64자 제한과 겹치지 않게 도메인 쪽을 늘린다)
  const at100 = `${repeat('a', 10)}@${repeat('b', 50)}.${repeat('c', 38)}`;
  assert.equal(at100.length, 100);
  assert.equal(v.validateEmail(at100), '');
  assert.equal(v.validateEmail(`${at100}c`), '이메일은 100자 이하로 입력해 주세요.');
  assert.equal(v.validateEmail('a@'), '이메일 형식이 올바르지 않습니다.');
});

test('가입 비밀번호: 영문·숫자 포함, 공백 없이 8~64자', () => {
  const required = '비밀번호를 입력해 주세요.';
  const policy = '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.';
  assert.equal(v.validateSignupPassword(''), required);
  assert.equal(v.validateSignupPassword('        '), required);
  assert.equal(v.validateSignupPassword('abc1234'), policy); // 7자
  assert.equal(v.validateSignupPassword('abcd1234'), ''); // 8자
  assert.equal(v.validateSignupPassword(`${repeat('a', 63)}1`), ''); // 64자
  assert.equal(v.validateSignupPassword(`${repeat('a', 64)}1`), policy); // 65자
  assert.equal(v.validateSignupPassword('password'), policy); // 숫자 없음
  assert.equal(v.validateSignupPassword('12345678'), policy); // 영문 없음
  assert.equal(v.validateSignupPassword('비밀번호12345678'), policy); // 한글만, 영문 없음
  assert.equal(v.validateSignupPassword('abcd!@#$1'), ''); // 특수문자 허용
  assert.equal(v.validateSignupPassword('ABCD1234'), ''); // 대문자도 영문
});

test('가입 비밀번호: 공백은 Java \\s 기준 (일반 공백·탭은 막고 전각 공백은 서버처럼 통과)', () => {
  const policy = '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.';
  assert.equal(v.validateSignupPassword('abcd 1234'), policy);
  assert.equal(v.validateSignupPassword('abcd\t1234'), policy);
  assert.equal(v.validateSignupPassword('abcd\n1234'), policy);
  assert.equal(v.validateSignupPassword('abcd　1234'), '');
  assert.equal(v.validateSignupPassword('abcd 1234'), '');
  // Java .은 줄 구분 문자를 건너지 못해 숫자 확인이 실패한다 (서버도 거부)
  assert.equal(v.validateSignupPassword('abcd 1234'), policy);
  // Java \d는 0~9만 숫자로 본다 (아랍 숫자는 숫자가 아님)
  assert.equal(v.validateSignupPassword('١٢٣٤abcd'), policy);
});

test('로그인 비밀번호: 비어 있지만 않으면 통과 (예전 정책 비밀번호도 로그인)', () => {
  assert.equal(v.validateLoginPassword(''), '비밀번호를 입력해 주세요.');
  assert.equal(v.validateLoginPassword('   '), '비밀번호를 입력해 주세요.');
  assert.equal(v.validateLoginPassword('a'), '');
  assert.equal(v.validateLoginPassword('password'), '');
});

test('비밀번호 확인: 비어 있음·불일치·일치', () => {
  assert.equal(v.validatePasswordConfirm('abcd1234', ''), '비밀번호를 한 번 더 입력해 주세요.');
  assert.equal(v.validatePasswordConfirm('abcd1234', 'abcd123'), '비밀번호가 일치하지 않습니다.');
  assert.equal(v.validatePasswordConfirm('abcd1234', 'abcd1234 '), '비밀번호가 일치하지 않습니다.');
  assert.equal(v.validatePasswordConfirm('abcd1234', 'abcd1234'), '');
});

test('닉네임: 앞뒤 공백을 지우고 2~12자', () => {
  const length = '닉네임은 2~12자로 입력해 주세요.';
  assert.equal(v.validateNickname(''), '닉네임을 입력해 주세요.');
  assert.equal(v.validateNickname('   '), '닉네임을 입력해 주세요.');
  assert.equal(v.validateNickname('가'), length);
  assert.equal(v.validateNickname(' 가 '), length);
  assert.equal(v.validateNickname('가나'), '');
  assert.equal(v.validateNickname(repeat('가', 12)), '');
  assert.equal(v.validateNickname(` ${repeat('가', 12)} `), '');
  assert.equal(v.validateNickname(repeat('가', 13)), length);
  assert.equal(v.validateNickname('가 나'), ''); // 가운데 공백은 글자로 센다
});

test('상태 메시지: 앞뒤 공백을 지우고 60자 이하', () => {
  assert.equal(v.validateStatusMessage(''), '');
  assert.equal(v.validateStatusMessage(repeat('가', 60)), '');
  assert.equal(v.validateStatusMessage(` ${repeat('가', 60)} `), '');
  assert.equal(v.validateStatusMessage(repeat('가', 61)), '상태 메시지는 60자 이하로 입력해 주세요.');
});

test('생일: 1900-01-01 이후, 오늘 이전', () => {
  const today = new Date(2026, 10, 9); // 2026-11-09 (기기 날짜)
  assert.equal(v.toDateString(today), '2026-11-09');
  assert.equal(v.validateBirthday('', today), '생일을 입력해 주세요.');
  assert.equal(v.validateBirthday('2000/01/01', today), '생일을 다시 확인해 주세요.');
  assert.equal(v.validateBirthday('1899-12-31', today), '생일을 다시 확인해 주세요.');
  assert.equal(v.validateBirthday('1900-01-01', today), '');
  assert.equal(v.validateBirthday('2026-11-08', today), '');
  assert.equal(v.validateBirthday('2026-11-09', today), '생일은 오늘 이전 날짜로 입력해 주세요.');
  assert.equal(v.validateBirthday('2027-01-01', today), '생일은 오늘 이전 날짜로 입력해 주세요.');
});

test('약관: 필수 약관을 모두 동의해야 통과', () => {
  const message = '필수 약관에 모두 동의해 주세요.';
  assert.equal(v.validateAgreements([]), message);
  assert.equal(v.validateAgreements([true, false]), message);
  assert.equal(v.validateAgreements([true, true]), '');
});

test('글자 수 제한 값은 서버와 같다', () => {
  assert.deepEqual({ ...v.AUTH_LIMITS }, {
    emailMax: 100, passwordMin: 8, passwordMax: 64, nicknameMin: 2, nicknameMax: 12, statusMessageMax: 60,
  });
  assert.equal(v.BIRTHDAY_MIN_DATE, '1900-01-01');
});

test('비밀번호 재설정 인증 코드: 앞뒤 공백을 지우고 숫자 6자리 (S15P31C109-344)', () => {
  const empty = '인증 코드를 입력해 주세요.';
  const format = '인증 코드는 숫자 6자리로 입력해 주세요.';
  assert.equal(v.validateResetCode(''), empty);
  assert.equal(v.validateResetCode('   '), empty);
  assert.equal(v.validateResetCode('123456'), '');
  assert.equal(v.validateResetCode('012345'), '');      // 0으로 시작해도 된다
  assert.equal(v.validateResetCode(' 123456 '), '');    // 앞뒤 공백은 지우고 보낸다
  assert.equal(v.validateResetCode('12345'), format);
  assert.equal(v.validateResetCode('1234567'), format);
  assert.equal(v.validateResetCode('12a456'), format);
  assert.equal(v.validateResetCode('123 456'), format);
  assert.equal(v.validateResetCode('１２３４５６'), format); // 전각 숫자: 서버 \d도 통과하지 않는다
  assert.equal(v.RESET_CODE_LENGTH, 6);
});

test('재설정 새 비밀번호는 가입과 같은 규칙을 쓴다', () => {
  assert.equal(v.validateSignupPassword('onlyletters'), '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.');
  assert.equal(v.validateSignupPassword('peach5678'), '');
  assert.equal(v.validatePasswordConfirm('peach5678', 'peach5679'), '비밀번호가 일치하지 않습니다.');
});
