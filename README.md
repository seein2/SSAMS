# SSAMS (Grow Up)

SSAMS는 수영 수업 운영과 학생별 기록을 관리하는 웹 서비스입니다.
관리자는 학생과 수업을 관리하고, 관리자와 코치는 출석·수영 기록을 입력합니다.
학부모는 연결된 자녀의 일정과 기록, 공지를 확인할 수 있습니다.
홈 화면에 설치되는 앱 이름은 **Grow Up**입니다.

## 주요 기능

- **학생 관리**: 학생 정보, 수영 수준, 활동 상태, 대표 학부모 연결 관리
- **수업과 출석**: 정기수업, 참여기간, 일정 변경, 출석·결석 관리
- **수영 기록**: 일반 기록 입력과 기록 이력, 개인 최고 기록, 그래프 조회
- **인터벌**: 학생별 타이머 측정, 훈련 자동 저장과 이력 조회, 연결 복구 시 미저장 결과 재전송
- **공지와 사진**: 전체 또는 특정 학생을 대상으로 공지와 사진 공유
- **계정과 권한**: 학부모 초대 가입 및 관리자·코치·학부모별 접근 권한
- **이용 편의**: 한국어·영어 지원, 자녀별 대시보드, 홈 화면 앱 설치

## 사용 기술

Java 21과 Spring Boot 기반의 모듈형 모놀리스로 구성되어 있습니다.
Thymeleaf로 화면을 제공하고, Spring Security로 인증·권한을 관리하며,
MySQL·Spring Data JPA·Flyway로 데이터를 관리합니다.
운영 환경은 Docker Compose와 OCI Object Storage를 사용합니다.

## 로컬 실행

JDK 21과 실행 중인 Docker Engine·Compose가 필요합니다. 저장소 루트에서 실행합니다.

```bash
./gradlew bootRun --args='--spring.profiles.active=local'
```

[http://localhost:8080](http://localhost:8080)에서 접속합니다. `local` 프로필은 `compose.yaml`의 MySQL을
시작하고 접속 정보를 자동으로 연결합니다. Flyway가 테이블을 준비하며 사진은 기본적으로
`~/.ssams/notice-images`에 저장합니다. 공휴일 API·푸시 알림·사진 경로를 설정하려면
`.env.example`을 `.env`로 복사해 필요한 값만 채웁니다. 기본값으로 실행할 때는 `.env`가 필요 없습니다.

기본 계정은 자동 생성하지 않습니다. [계정 생성 절차](deploy/accounts/README.md)의 해시 생성과 SQL을 사용하며,
로컬 DB에는 `docker compose exec mysql mysql --user=ssams --password --database=ssams`로 접속합니다.
비밀번호는 `compose.yaml`의 로컬 개발용 값을 사용합니다.

## 검증

Java 통합 테스트는 Testcontainers로 MySQL을 실행하므로 Docker가 필요합니다.
브라우저 로직 테스트는 Node.js의 기본 테스트 실행기를 사용하며 npm 설치는 필요 없습니다.

```bash
node --test src/test/js/*.test.cjs
bash deploy/backup/test-backup.sh
./gradlew build
```

기능 코드는 `src/main/java/com/ssams` 아래의 기능별 패키지에, 화면과 정적 파일은
`src/main/resources/templates`와 `static`에 둡니다. 개발 규칙은 [AGENTS.md](AGENTS.md)를 따릅니다.

## 운영

운영은 `compose.prod.yaml`과 `prod` 프로필을 사용합니다. 로컬 파일 저장과 달리 사진은
OCI 비공개 버킷에 저장하고, 세션 쿠키는 HTTPS에서만 전송합니다.

- [배포·업데이트·복구 안내](deploy/README.md)
- [관리자·강사 계정 생성](deploy/accounts/README.md)
- [Mac 수동 DB 백업](deploy/backup/README.md)
