# 관리자 웹 배포 인수 자료 (인프라 전달용)

- 받는 사람: 인프라 김채원 (Jira S15P31C109-160 "관리자 웹 빌드·라우팅 또는 배포 제외 합의")
- 작성: 오양호, 2026-11-11 (S15P31C109-338). 기준 커밋: `dev` 1f2170a (337 병합 뒤)
- 갱신: 2026-11-11 (S15P31C109-355). 관리자 화면·API(339~343)가 `dev` d06ad7f까지 병합됐다. 빌드·nginx 요구는 그대로이고, **메인 API도 d06ad7f 이후의 dev로 같이 배포**해야 한다 (2절). IP 제한은 두지 않기로 했다 (8절)
- 관리자 웹이 무엇인지는 [README](../README.md)와 [아키텍처 v10](../../docs/architecture/architecture_latest.md) 주요 흐름 5에 있다. 이 문서는 **서버에 올릴 때 필요한 것**만 적는다.
- 비밀값은 없다. 관리자 웹은 브라우저로 내려가는 정적 파일이라 비밀값을 넣으면 안 된다.

## 160번 항목 대조

| 160번이 요구한 항목 | 답 | 이 문서 |
| --- | --- | --- |
| 최초 배포 포함 여부 | **포함한다** (명세서 필수 기능) | - |
| 코드 경로·커밋 | `admin-web/`, `dev` 1f2170a | 1절 |
| 빌드 명령·도구 | `npm ci` → `npm run build`, Node 24 | 1절 |
| 정적 산출물 | `admin-web/dist/` | 1절 |
| `/admin` 라우팅 요구 | 기준 경로 `/admin/`, 없는 주소는 `index.html`로 | 3절 |
| 하위 화면 직접 접속·새로고침 | 위 규칙으로 처리 | 3절 |

## 1. 코드와 빌드

| 항목 | 값 |
| --- | --- |
| 코드 위치 | 저장소 최상위 `admin-web/` (앱 `frontend/`와 별개 프로젝트. 서로 의존하지 않는다) |
| 도구 | Node 24 (확인한 버전: 24.18 Windows, 24.22 Linux). Vite 8이 요구하는 최소는 Node 20.19 또는 22.12 |
| 설치 | `admin-web/`에서 `npm ci` (`package-lock.json` 그대로 설치) |
| 빌드 | `npm run build` (타입 검사 후 빌드. 리눅스 컨테이너에서 약 8초) |
| 산출물 | `admin-web/dist/` 폴더 전체: `index.html` + `assets/` (JS 1개·CSS 1개, 합계 약 0.8MB) |
| 검사(선택) | `npm run test` (단위 테스트 6개), `npm run lint` |
| 빌드 때 넣는 환경변수 | **없다**. 서버 주소를 빌드에 넣지 않는다 (4절) |

- 빌드 때 "500kB보다 큰 파일이 있다"는 경고가 나오지만 오류가 아니다.
- Jenkins에 Node를 설치하지 않고 빌드하려면 부록 A의 Docker 명령을 쓸 수 있다.
- 산출물은 Git에 올리지 않는다 (`dist/`는 `.gitignore`). 배포할 때마다 빌드한다.

## 2. 실행 방식

- **실행하는 프로세스가 없다.** 컨테이너·포트·헬스체크·재시작 정책 대상이 아니다. nginx가 파일을 읽어 주기만 한다.
- **상태가 없다.** DB·Redis·볼륨을 쓰지 않는다. `dist/` 내용을 통째로 바꾸면 배포가 끝난다.
- 메인 API와 **같은 커밋으로 맞출 필요는 없지만**, 관리자 웹이 부르는 API가 메인 API에 먼저 있어야 한다. 관리자 API(`/api/admin/**`)는 339~343에서 추가돼 `dev` d06ad7f에 모두 들어 있다. 관리자 웹을 올릴 때 메인 API도 그 커밋 이후의 dev로 같이 배포한다 (관리자 웹만 올리면 화면은 뜨지만 데이터가 나오지 않는다).

## 3. nginx 요구 사항

관리자 웹은 주소가 `/admin/members`처럼 바뀌어도 실제 파일은 `index.html` 하나다 (화면 전환을 브라우저 안에서 한다). 그래서 아래 네 가지가 필요하다.

| 요구 | 이유 |
| --- | --- |
| `/admin/` 아래로 `dist/` 내용을 서빙 | 빌드 결과의 파일 주소가 `/admin/assets/...`로 고정돼 있다 (`vite.config.ts`의 `base`) |
| `/admin/` 아래에서 파일이 없는 주소는 `/admin/index.html`을 200으로 응답 | `/admin/members`를 직접 열거나 새로고침해도 화면이 떠야 한다 |
| `/admin/assets/` 아래에서 파일이 없으면 404 | 없는 JS를 요청했는데 HTML이 오면 원인을 찾기 어렵다 |
| `/api`는 지금처럼 메인 API로 | 관리자 웹은 같은 주소의 `/api`를 부른다 (4절). 새 경로를 열 필요가 없다 |

캐시는 다음을 권한다. `assets/` 파일은 빌드할 때마다 이름이 바뀌므로 오래 캐시해도 되고, `index.html`은 캐시하면 새 배포가 반영되지 않는다.

- `/admin/assets/*`: `Cache-Control: public, max-age=31536000, immutable`
- 그 밖의 `/admin/*`(= `index.html`): `Cache-Control: no-cache`

### 참고 설정 (nginx 1.29에서 확인)

`dist/` **안의 내용**을 서버의 `<웹 루트>/admin/` 폴더에 복사한다고 가정한다 (예: `/srv/peachtalk/www/admin/index.html`). 폴더 위치는 인프라가 정한다.

```nginx
location = /admin {
    return 301 /admin/;
}

location /admin/ {
    root /srv/peachtalk/www;              # 이 아래 admin/ 폴더에 dist 내용
    try_files $uri /admin/index.html;
    add_header Cache-Control "no-cache";
}

location /admin/assets/ {
    root /srv/peachtalk/www;
    try_files $uri =404;
    add_header Cache-Control "public, max-age=31536000, immutable";
}
```

- `alias` 대신 `root`를 쓴 이유: `alias`와 `try_files`를 같이 쓰면 경로 계산이 헷갈리기 쉽다. 폴더 이름을 `admin`으로 두면 `root`만으로 된다.
- 서버 블록에 다른 `add_header`가 있으면 `location` 안에서 `add_header`를 쓸 때 상위 것이 빠진다 (nginx 규칙). 보안 헤더를 쓰고 있다면 같이 적어야 한다.

## 4. API 주소와 환경변수

- 관리자 웹은 **같은 주소의 `/api`** 만 부른다 (코드에 `/api`로 고정). 서버 도메인이 바뀌어도 다시 빌드할 필요가 없다.
- 그래서 메인 API에 CORS 설정이 필요 없다. 관리자 웹을 서빙하는 **같은 도메인에서 `/api`가 메인 API로 연결**돼 있어야 한다 (`/admin`만 다른 도메인에 두면 API 호출이 실패한다).
- 부르는 API: `/api/auth/login`·`reissue`·`logout`, `/api/admin/**`(캐릭터·회원·대화·구독·결제·대시보드). 모두 기존 `/api` 프록시로 간다.
- `.env.example`의 `API_PROXY_TARGET`은 **로컬 개발 서버 전용**이다. 서버 배포와 무관하다.

## 5. 관리자 계정

관리자 지정 화면이 없다. 앱에서 가입한 계정을 DB에서 관리자로 바꾼다. 서버에 첫 관리자가 필요할 때 DB 접근 권한이 있는 사람이 실행한다.

```sql
UPDATE members SET role = 'ADMIN' WHERE email = '관리자로 쓸 계정 이메일';
```

역할을 바꾼 뒤에는 다시 로그인해야 한다. 회수는 `role`을 `MEMBER`로 되돌린다 (메인 API가 요청마다 DB를 다시 봐서 바로 막힌다).

## 6. 정상 판정 방법

배포 뒤 아래를 확인한다. `<주소>`는 서버 도메인.

| 확인 | 기대 결과 |
| --- | --- |
| `curl -I https://<주소>/admin` | 301, `Location: /admin/` |
| `curl -I https://<주소>/admin/` | 200, `text/html`, `Cache-Control: no-cache` |
| `curl -I https://<주소>/admin/members` | 200, `text/html` (새로고침 처리) |
| `curl -I https://<주소>/admin/assets/<index.html에 적힌 JS 파일 이름>` | 200, `application/javascript`, 1년 캐시 |
| `curl -I https://<주소>/admin/assets/nope.js` | 404 |
| 브라우저로 `https://<주소>/admin/` | 로그인 화면("피치톡 관리자") |
| 관리자 계정으로 로그인 | 왼쪽 메뉴(대시보드·캐릭터·회원·구독·결제)가 보인다 |
| 일반 회원 계정으로 로그인 | "관리자 계정이 아닙니다." |

## 7. 확인한 것과 못 한 것 (2026-11-11, 로컬)

확인함

- `dev` 1f2170a의 `admin-web/`만 깨끗한 폴더에 꺼내 **리눅스 컨테이너**(`node:24-alpine`)에서 `npm ci` → `npm run build` → `npm run test` → `npm run lint` 통과.
- 그 산출물을 nginx 1.29 컨테이너에 3절 참고 설정으로 붙여 6절의 `curl` 항목이 모두 기대대로 나옴.
- 같은 nginx로 `/api`를 로컬 메인 API에 넘겨, 브라우저에서 관리자 로그인 → `/admin/members` 새로고침 → 메뉴 표시 확인.

확인 못 함

- EC2의 호스트 nginx·HTTPS·실제 도메인에서의 동작.
- Jenkins에서의 빌드 (Node 설치 여부를 모른다).

## 8. 인프라가 정할 것

- 산출물을 둘 서버 폴더와, Jenkins가 빌드해 그 폴더로 옮기는 방법.
- 서버 DB에서 첫 관리자 계정을 지정할 사람 (5절의 SQL. DB 접근 권한이 필요하다).

정해진 것: 관리자 화면에 **IP 제한은 두지 않는다** (2026-11-11 결정). 로그인과 관리자 권한 확인으로만 막는다. nginx에 허용 IP 설정을 넣지 않는다.

## 부록 A. Node 없이 Docker로 빌드하기 (확인함)

저장소 최상위에서 실행한다. 끝나면 `admin-web/dist/`가 생긴다.

```bash
docker run --rm -v "$PWD/admin-web:/app" -w /app node:24-alpine sh -c "npm ci && npm run build"
```

확인한 범위: 이 명령으로 리눅스 컨테이너 안에서 설치·빌드가 끝나고 `dist/`가 생기는 것까지. 리눅스 호스트에서는 컨테이너가 만든 `admin-web/node_modules`·`dist`의 소유자가 root가 될 수 있다 (Windows에서 확인해 소유자 문제는 확인하지 못했다). Jenkins 작업 폴더 정리에 걸리면 인프라 쪽 방식에 맞춰 조정한다.
