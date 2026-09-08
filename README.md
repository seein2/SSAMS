# SSAMS

## Docker 배포

Oracle Ubuntu 인스턴스에서 Java 앱과 MySQL을 Docker로 실행하는 방법은
[배포 안내](deploy/README.md)를 참고합니다. 기존 `compose.yaml`은 로컬 개발용이며,
배포에는 `compose.prod.yaml`을 단독으로 사용합니다.

## 홈 화면 앱 설치와 로컬 확인 (#22)

SSAMS는 Web App Manifest로 앱 이름·아이콘·시작 주소를 제공하며, 설치 후에는
일반 브라우저 주소창 없는 별도 창(`standalone`)으로 실행됩니다. 시작 주소는 `/`이고
로그인 여부와 계정 역할에 따른 기존 화면 이동을 사용합니다.

이번 범위에는 Service Worker, 오프라인 조회·저장, 푸시 알림, 앱스토어 등록이 없습니다.
인터넷과 실행 중인 서버가 필요하며, 개인정보 화면의 기존 `Cache-Control: no-store` 정책을 유지합니다.

### 로컬에서 시작하기

Java 21과 Docker를 준비하고 Docker를 실행한 뒤 저장소 루트에서 실행합니다.
`local` 프로필이 `compose.yaml`의 MySQL을 자동으로 시작하고 연결합니다.

```bash
./gradlew bootRun --args='--spring.profiles.active=local'
```

데스크톱 Chrome에서 [http://localhost:8080](http://localhost:8080)을 엽니다.
브라우저가 신뢰하는 루프백 주소인 `localhost`는 HTTP로 로컬 설치를 시험할 수 있습니다.
새 DB에는 로그인 계정이 자동 생성되지 않으므로 역할별 흐름 확인에는 기존 테스트 계정이 필요합니다.
공휴일 API 키는 선택 사항이며 필요한 경우 `.env.example`을 참고해 `.env`에 입력합니다.

휴대폰에서 `localhost`는 그 휴대폰 자신을 가리킵니다. PC의 `http://192.168.x.x:8080`에
접속하는 방식은 HTTPS 설치 검증을 대신하지 못합니다. 실제 기기에서는 기기가 신뢰하는 인증서가
적용된 HTTPS 테스트 주소를 사용하세요. [로컬 HTTPS 기준](https://web.dev/articles/when-to-use-local-https)

### 설치와 설정 확인

| 환경 | 설치 방법 |
| --- | --- |
| 데스크톱 Chrome | 주소창의 설치 아이콘 또는 브라우저 메뉴의 설치 항목 |
| Android Chrome | 브라우저 메뉴의 앱 설치 또는 홈 화면에 추가 |
| iPhone·iPad Safari | 공유 → 홈 화면에 추가 → '웹 앱으로 열기'가 표시되면 켜고 추가 |

메뉴 이름은 브라우저·OS 버전에 따라 달라질 수 있습니다.
[Chrome 설치 조건](https://web.dev/articles/install-criteria),
[iPhone 설치 안내](https://support.apple.com/en-euro/guide/iphone/iphea86e5236/ios)

Chrome 개발자 도구의 **Application → Manifest**에서 이름 `SSAMS`, 시작 주소 `/`,
표시 모드 `standalone`, 아이콘과 설치 오류를 확인합니다. 아이콘의 maskable 안전 영역을 켜서
로고가 잘리지 않는지도 확인합니다. [Chrome 검사 방법](https://developer.chrome.com/docs/devtools/progressive-web-apps)

아래 주소는 로그인 없이 `200`으로 열려야 하며 로그인 페이지로 이동하면 안 됩니다.
개발자 도구의 Network에서 응답 상태와 `Content-Type`을 함께 확인합니다.
Manifest와 아래 아이콘 모두 `Cache-Control: no-cache`로 재사용 전에 서버에서 변경 여부를 확인합니다.

| 경로 | 응답 |
| --- | --- |
| `/manifest.webmanifest` | `application/manifest+json` |
| `/images/app-icon-192.png` | `image/png`, 192×192 |
| `/images/app-icon-512.png` | `image/png`, 512×512, 일반·maskable 아이콘 |
| `/images/apple-touch-icon.png` | `image/png`, 180×180 |

아이콘은 내장 `image_gen`으로 원본 GU 심볼을 바탕으로 “GU 문자를 제외한 기존 삼지창·파도·태양 심볼을
흰 정사각형, 중앙 안전 영역에 배치”하도록 생성한 뒤 위 표준 크기로 리사이즈했습니다.

### 설치 후 수동 점검표

아래 항목은 **아직 수동 검증하지 않았습니다.** 각 기기에서 설치한 앱을 열어 확인하고
결과와 OS·브라우저 버전을 기록합니다. 데스크톱의 모바일 화면 모드는 실제 휴대폰 검증을 대신하지 않습니다.

| 확인 항목 | 데스크톱 Chrome | Android Chrome | iPhone·iPad Safari |
| --- | --- | --- | --- |
| 설치된 이름·아이콘, 주소창 없는 실행 | 미실시 | 미실시 | 미실시 |
| 비로그인 시작 → 로그인 화면 | 미실시 | 미실시 | 미실시 |
| 학부모·관리자·강사 로그인 → 각 역할의 첫 화면 | 미실시 | 미실시 | 미실시 |
| 일정·기록·공지 이동, 자녀 전환 | 미실시 | 미실시 | 미실시 |
| 화면 안의 이전·목록 이동, 기기가 제공하는 뒤로 가기 | 미실시 | 미실시 | 미실시 |
| 로그아웃 후 뒤로 가기·재실행 시 보호 화면 접근 차단 | 미실시 | 미실시 | 미실시 |
| 세션 만료 후 다음 보호 화면 요청 시 재로그인 | 미실시 | 미실시 | 미실시 |

기본 세션 만료는 마지막 요청 후 30분입니다. 로컬에서 짧게 시험하려면 실행 인자에
`--server.servlet.session.timeout=1m`을 추가하고 로그인 후 요청 없이 기다립니다.

## 대한민국 공휴일 동기화 설정

공공데이터포털에서 발급받은 한국천문연구원 특일 정보 API의 디코딩 인증키를
운영체제, IDE 실행 설정 또는 배포 환경의 환경변수로 주입합니다.

```text
SSAMS_OFFICIAL_HOLIDAY_SERVICE_KEY=발급받은_디코딩_인증키
```

로컬 개발에서는 `.env.example`을 복사한 `.env` 파일에 값을 입력할 수 있습니다.
Spring Boot는 저장소 루트의 `.env`를 선택적으로 읽으며, 이 파일은 Git에서 제외됩니다.
배포 환경에서는 파일 대신 실행 환경의 환경변수로 값을 주입합니다.

## 공지 사진의 비공개 저장소

사진은 기본적으로 실행 사용자의 `.ssams/notice-images` 디렉터리에 저장됩니다.
다른 위치를 사용하려면 `SSAMS_NOTICE_IMAGE_DIRECTORY`에 절대 경로를 지정합니다.
Git 저장소와 공개 `static`·`public` 경로 내부는 사용할 수 없습니다.
배포 시에는 별도로 준비한 영속 볼륨을 연결해야 합니다.

JPEG·PNG를 사진당 5MiB, 합계 25MiB, 공지당 5장까지 받습니다. 실제 파일을
디코딩해 원본 2,000만 화소 이하인지 검사하고 긴 변을 최대 2048px로 축소한 뒤
휴대폰 JPEG의 회전 방향을 보정한 메타데이터 없는 상세용 파일 하나만 저장합니다.
원본과 썸네일은 보관하지 않습니다.
수정 시 파일 선택은 브라우저에서 복원할 수 없으므로 입력 오류 후에는 다시 선택해야 합니다.

공지 삭제는 사진 레코드를 포함한 영구 삭제입니다. 파일은 DB commit 후 제거하며,
삭제 실패나 commit 직후 프로세스 중단에 대비해 `notice_image_deletion`에 삭제 대기 기록을
남깁니다. `NoticeImageService.retryPendingDeletions()`는 한 번에 최대 100건을 재시도하는
애플리케이션 진입점입니다. 공개 웹 엔드포인트나 자동 배치 정리 기능은 제공하지 않습니다.
DB 변경이 rollback되면 새로 만든 파일만 보상 삭제하고 기존 파일은 유지합니다.

이미지 URL에는 저장 파일명과 다른 공개 식별자를 사용합니다. 파일 읽기마다 현재 계정,
자녀 소유권, 공지 공개 대상을 확인하며 권한이 없거나 삭제된 이미지는 같은 404를 반환합니다.
