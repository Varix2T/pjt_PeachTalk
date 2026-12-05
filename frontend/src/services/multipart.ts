import { Platform } from 'react-native';
import { File } from 'expo-file-system';

// Expo SDK 57의 기본 fetch(expo/fetch)는 React Native식 { uri, name, type } 파트를 지원하지 않는다
// (요청 전에 오류가 나서 앱에는 "서버에 연결하지 못했습니다"로 보인다).
// 문자열·Blob·bytes()를 가진 객체만 받으므로, 파트를 bytes()로 내용을 돌려주는 객체로 만든다.
// name은 파일 이름(filename), type은 파트의 Content-Type으로 쓰인다.
interface BytesPart { name: string; type: string; bytes(): Promise<Uint8Array> }

const bytesPart = (name: string, type: string, read: () => Uint8Array | Promise<Uint8Array>): BytesPart =>
  ({ name, type, bytes: async () => read() });

// Spring @RequestPart의 JSON 파트에는 application/json Content-Type이 필요하다.
export async function multipartRequest(request: unknown, images: { profileImage?: string; backgroundImage?: string } = {}) {
  const form = new FormData();
  const json = JSON.stringify(request);
  if (Platform.OS === 'web') {
    form.append('request', new Blob([json], { type: 'application/json' }), 'request.json');
  } else {
    // 비밀번호가 든 JSON은 메모리에서만 인코딩하고 디스크에 쓰지 않는다.
    form.append('request', bytesPart('request.json', 'application/json', () => new TextEncoder().encode(json)) as unknown as Blob);
  }
  for (const [name, uri] of Object.entries(images)) {
    if (!uri) continue;
    const png = /\.png(?:\?|$)/i.test(uri);
    const fileName = `${name}.${png ? 'png' : 'jpg'}`;
    if (Platform.OS === 'web') {
      const response = await fetch(uri);
      if (!response.ok) throw new Error('사진 파일을 읽지 못했습니다.');
      form.append(name, await response.blob(), fileName);
    } else {
      // 사진은 보낼 때 읽는다. 실제 형식은 서버가 파일 첫 바이트로 다시 판단한다.
      form.append(name, bytesPart(fileName, png ? 'image/png' : 'image/jpeg', () => new File(uri).bytes()) as unknown as Blob);
    }
  }
  return form;
}
