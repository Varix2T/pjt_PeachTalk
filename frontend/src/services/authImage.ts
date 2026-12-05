import { API_CONFIG } from './apiConfig';

// <Image source>에 넣는 원격 이미지 값. headers는 우리 서버 이미지에만 붙는다
export interface RemoteImageSource {
  uri: string;
  headers?: Record<string, string>;
}

// 회원 이미지는 비공개 S3에 있어 서버 이미지 조회 API(GET /api/images/{키})로만 받는다 (S15P31C109-207·319)
// 이 API는 로그인이 필요하므로 우리 API 주소의 /images/ 아래 주소일 때만 true
// 주소를 해석해 출처(프로토콜·호스트·포트)까지 비교한다. 다른 서버로 토큰이 나가지 않게 하기 위해서다
export function isApiImageUrl(uri: string): boolean {
  let base: URL;
  let target: URL;
  try {
    base = new URL(API_CONFIG.baseUrl);
    target = new URL(uri);
  } catch {
    return false;
  }
  if (target.username || target.password || target.origin !== base.origin) return false;
  const prefix = `${base.pathname.replace(/\/+$/, '')}/images/`;
  return target.pathname.startsWith(prefix) && target.pathname.length > prefix.length;
}

// 우리 서버 이미지면 Authorization 헤더를 붙이고, 그 밖의 주소(기기 사진 file://, 다른 서버)는 그대로 둔다
// 토큰이 없으면(로그아웃 상태) 헤더 없이 보낸다 → 서버가 401을 주고 화면은 기본 이미지로 바뀐다
// token을 넘기지 않으면 지금 세션의 Access Token을 쓴다
export function authImageSource(uri: string, token: string | null = API_CONFIG.authToken): RemoteImageSource {
  if (!token || !isApiImageUrl(uri)) return { uri };
  return { uri, headers: { Authorization: `Bearer ${token}` } };
}
