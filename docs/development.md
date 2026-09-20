# 로컬 개발 안내

[프로젝트 소개](../README.md) · [운영 배포 안내](../deploy/README.md)

## 로컬 실행

JDK 21과 실행 중인 Docker Engine·Compose가 필요합니다. 저장소 루트에서 실행합니다.

```bash
./gradlew bootRun --args='--spring.profiles.active=local'
```

[http://localhost:8080](http://localhost:8080)에서 접속합니다. `local` 프로필은 `compose.yaml`의 MySQL을
시작하고 접속 정보를 자동으로 연결합니다. Flyway가 테이블을 준비하며 사진은 기본적으로
`~/.ssams/notice-images`에 저장합니다. 공휴일 API·푸시 알림·사진 경로를 설정하려면
`.env.example`을 `.env`로 복사해 필요한 값만 채웁니다. 기본값으로 실행할 때는 `.env`가 필요 없습니다.

기본 계정은 자동 생성하지 않습니다. [계정 생성 절차](../deploy/accounts/README.md)의 해시 생성과 SQL을 사용하며,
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
`src/main/resources/templates`와 `static`에 둡니다. 개발 규칙은 [AGENTS.md](../AGENTS.md)를 따릅니다.
