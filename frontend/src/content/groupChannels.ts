import type { Character } from '../types/character';

// 앱 안에 공식 채널 화면이 있는 그룹: 그룹 코드(서버 character_groups.code) → 채널 화면 이름
// 채널 화면은 그룹 소개·영상·게시글을 앱에 직접 넣어 둔 정적 페이지라, 화면을 만든 그룹만 여기에 적는다.
// 관리자가 새로 등록한 다른 IP 그룹의 캐릭터는 여기 없으므로 채널 버튼이 나오지 않는다
// 그룹 채널 API가 생기면 이 표 대신 서버 값으로 바꾼다
export const GROUP_CHANNEL_SCREENS = {
  peachgirls: 'PeachGirls',
} as const;

export type GroupChannelScreen = typeof GROUP_CHANNEL_SCREENS[keyof typeof GROUP_CHANNEL_SCREENS];

// 피치걸스 채널 화면이 보여 줄 그룹
export const PEACH_GIRLS_GROUP_CODE = 'peachgirls';

const hasOwn = (code: string): code is keyof typeof GROUP_CHANNEL_SCREENS =>
  Object.prototype.hasOwnProperty.call(GROUP_CHANNEL_SCREENS, code);

/**
 * 캐릭터 소속 그룹의 채널 화면. 없으면 null (채널 버튼을 숨긴다).
 * groupCode를 보내지 않는 예전 서버면 그룹을 알 수 없으므로 지금까지처럼 피치걸스 채널을 연다
 * (서버가 배포되기 전에 앱이 먼저 나가도 피치걸스 멤버의 버튼이 사라지지 않게)
 */
export function groupChannelScreen(character: Pick<Character, 'groupCode'>): GroupChannelScreen | null {
  if (character.groupCode === undefined) return GROUP_CHANNEL_SCREENS[PEACH_GIRLS_GROUP_CODE];
  return hasOwn(character.groupCode) ? GROUP_CHANNEL_SCREENS[character.groupCode] : null;
}

/** 그 그룹 멤버인지. groupCode가 없는 예전 서버면 모두 멤버로 본다 (위와 같은 이유) */
export function isGroupMember(character: Pick<Character, 'groupCode'>, groupCode: string): boolean {
  return character.groupCode === undefined || character.groupCode === groupCode;
}
