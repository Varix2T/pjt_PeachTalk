# 프로필 채널 링크용 미니 캐릭터

현재 앱 프로필의 채널 링크에는 아래 로컬 미니 이미지를 사용한다. 로컬 대표·미니 매핑은 `API 연결 시 삭제 필요` 시작·끝 주석으로 표시했다. 서버 이미지 URL 코드는 현재 주석 처리했으며 API 연결 시 캐릭터 데이터의 `profileImageUrl`, `miniImageUrl`을 사용하도록 복원한다. 등록된 미니 이미지가 없는 캐릭터는 대표 사진을 표시한다.

기존 캐릭터 사진을 참고해 내장 `image_gen` 도구로 생성한 목업용 일러스트다. 원본 캐릭터 사진은 변경하지 않았다.

| 저장 파일 | 참고 이미지 | 이름 | 캐릭터 묘사 |
| --- | --- | --- | --- |
| `ayaa-mini.png` | `ayaa.png` | 아야 | long golden blonde hair, blue eyes, white shirt and burgundy bow, gently cheerful smile, holding a little microphone |
| `komi-mini.png` | `komi.png` | 코미 | long vivid red hair with straight bangs, rose-pink eyes, white shirt and burgundy bow, playful cheerful grin, one hand waving |
| `niah-mini.png` | `niah.png` | 니아 | short navy blue bob hair with straight bangs, blue eyes, white shirt and burgundy bow, gentle relaxed smile, hands making a tiny heart |

투명 배경 옵션을 사용했다. 아래 프롬프트의 `{name}`, `{description}`에 표의 이름과 캐릭터 묘사를 넣어 각각 호출했다.

```text
Use case: stylized-concept. Asset type: small circular avatar illustration in a React Native character profile. Create ONE polished adorable chibi anime bust portrait of {name}, preserving the identity in the reference: {description}. Oversized head, small shoulders and hands, clean readable silhouette, bright soft cel shading, matching cute Japanese idol chibi sticker art. Square composition, centered bust filling most of frame with comfortable margin around hair and hands. Full head, nothing cropped. Transparent background, no circle frame, no backdrop, no letters, no speech bubble, no watermark. This is a standalone miniature portrait icon, not a complete UI screen.
```
