// 캐릭터 등록·수정 폼이 같이 쓰는 입력 규칙

export const COLOR_RULE = { pattern: /^#[0-9A-Fa-f]{6}$/, message: '#RRGGBB 형식으로 입력해 주세요. (예: #FF8FA3)' }

// 캐릭터·그룹 코드: 영문 소문자·숫자·하이픈. 서버 규칙과 같다
export const CODE_RULE = {
  pattern: /^[a-z0-9]+(-[a-z0-9]+)*$/,
  message: '영문 소문자·숫자·하이픈(-)만 쓸 수 있습니다. (예: lumi, star-light)',
}

export const required = (label: string) => ({
  required: true,
  whitespace: true,
  message: `${label}을(를) 입력해 주세요.`,
})
