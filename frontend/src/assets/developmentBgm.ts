// 개발용 설정으로 선택한 번들 BGM. 서버의 숫자 ID 대신 캐릭터 code로 찾는다.
export function getDevelopmentBgmSource(characterCode?: string): number | undefined {
  if (typeof __DEV__ === 'undefined' || !__DEV__
    || process.env.EXPO_PUBLIC_USE_LOCAL_BGM !== 'true') return undefined;

  switch (characterCode) {
    case 'ayaa':
      return require('../../assets/cinema/bgm/ayaa.wav');
    case 'komi':
      return require('../../assets/cinema/bgm/komi.wav');
    case 'niah':
      return require('../../assets/cinema/bgm/niah.wav');
    default:
      return undefined;
  }
}
