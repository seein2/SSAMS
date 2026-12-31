# 로컬 개발 안내

[프로젝트 소개](../README.md) · [운영 배포 안내](../deploy/README.md)

기능 코드는 `src/main/java/com/ssams` 아래의 기능별 패키지에, 화면과 정적 파일은
`src/main/resources/templates`와 `static`에 둔다.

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

저장소 루트에서 개발자와 AI가 같은 명령을 사용한다. 전체 검증에는 JDK 21, Docker,
Node.js(로컬 검증 버전 24), Bash와 백업 테스트용 기본 명령이 필요하다. npm 설치는 필요 없다.
Java 통합 테스트는 Testcontainers로 MySQL을 띄운다. Gradle은 테스트 작업 디렉터리를
`build/tmp/test`로 분리하여 루트의 `.env`를 피하고 공휴일·푸시 키를 비우며
사진 경로를 저장소 밖의 임시 위치로 지정한다. 운영 환경 변수와 자격 증명은 주입하지 않는다.

```bash
# 변경과 관련된 검사부터 선택
./gradlew test --tests '*ArchitectureTest'
./gradlew test --tests '*ChildRegistrationServiceIntegrationTest'
./gradlew test --tests '*IntervalRecordServiceIntegrationTest'
./gradlew test --tests '*DatabaseSchemaMigrationTest'
node --test src/test/js/theme.test.cjs
./gradlew jsTest
./gradlew backupTest

# 마지막에 전체 검증
./gradlew build
```

`build`의 `check`가 JUnit, Node 테스트와 합성 데이터 백업 회귀 검사를 실행한다.
각각 `./gradlew test`, `node --test src/test/js/*.test.cjs`, `bash deploy/backup/test-backup.sh`로도 확인할 수 있다.
`bootJar`는 배포용 패키징만 수행하므로 전체 검증을 별도로 마친다.

### develop PR 검증

[SSAMS CI](../.github/workflows/ci.yml)는 `develop` 대상 PR을 열거나 다시 열 때, 열린 PR의
작업 브랜치에 커밋이 반영될 때 실행한다. 같은 PR에서 이전 실행은 취소한다. Push 전용 실행과
경로별 생략 없이 단일 Job **SSAMS Verify**에서 PR의 임시 병합 결과를 검증한다.
Ubuntu 24.04, Temurin 21, Node.js 24와 러너의 Docker를 사용한다. MySQL은 기존 Testcontainers가
준비한다. 운영 키는 사용하지 않는다. 공식 Action을 갱신할 때 릴리스 태그와 전체 커밋 SHA를 함께 대조한다.

- 로컬 재현은 `docker version` 확인 후 `./gradlew build --no-daemon`으로 한다.
  PR의 Checks에서 실패 단계와 최초 오류를 확인한다. 30분 초과 시 이미지 다운로드와 테스트 시간을
  구분하고 검사 생략 없이 원인을 해결한다. 로그에 환경 변수·자격 증명·개인정보를 출력하지 않는다.
- 첫 실행과 같은 PR의 재실행에서 대기·Gradle 준비·빌드 시간과 캐시 적중 여부를 비교한다.
  Gradle 캐시는 GitHub 표준 캐시를 쓰는 `basic`으로 구성하고 같은 저장소의 PR만 저장한다.
  PR에서 생성한 캐시는 다른 PR과 공유되지 않는다.
- **저장소 설정은 별도 적용한다.** 워크플로만으로 병합은 차단되지 않는다. 최근 7일 내 성공한
  `SSAMS Verify`를 확인한 뒤 `protect-develop` Ruleset의 대상을 `develop`으로 한정한다.
  PR 필수, 승인 0명, GitHub Actions의 해당 검사 필수, 최신 기준 브랜치 반영 필수, 강제 푸시·삭제 차단,
  우회 대상 없음으로 활성화한다. 기존 Merge commit 방식을 유지한다.
- 활성화 후 테스트 PR에서 검사 대기·실패 시 병합 차단과 최신 실행 성공 시 병합 가능 여부를 확인한다.
  필수 검사 이름은 안정적으로 유지한다. 변경이 필요하면 새 검사를 병행해 성공을 확인하고 승인 후
  필수 대상을 전환한 다음 이전 검사를 제거한다. 장애 시 같은 이름으로 워크플로를 복구하고 재검증한다.

### 무엇을 확인할 수 있는가

- [ArchitectureTest](../src/test/java/com/ssams/ArchitectureTest.java)는 JDK의 jdeps로 컴파일된 클래스 간
  직접 참조를 분석한다. Controller → repository, application·domain·repository → web,
  다른 기능의 Controller·웹 Form 참조를 검사한다. 패키지와 이름, Spring Controller 애너테이션을 사용하므로
  관례 밖의 타입, 동적 호출, 실제 호출 순환, 잠금의 필요성은 코드 리뷰로 확인한다.
- 기능 간 참조를 일괄 금지하면 학생 등록과 비밀번호 초기화에서 잠금으로 보호하는 연결 관계를 놓칠 수 있다.
  새 양방향 참조는 어떤 행을 어떤 순서로 잠그고 언제 커밋하는지 검토한다.
- DB 변경은 신규 설치와 이전 버전 업그레이드, 권한 변경은 허용·거부 및 타인 데이터 접근을 확인한다.
  MockMvc와 Node 테스트 외에 화면은 로컬 합성 데이터로 모바일 폭과 주요 조작을 직접 확인한다.
- 신규·수정 테스트의 단계별 주석과 시나리오 품질, 민감 정보 노출, 기존 마이그레이션 보존은 수동 검토 대상이다.

### 실패 대응과 되돌리기

1. 실패한 작업 이름과 최초 원인을 찾는다. Java 결과는 `build/reports/tests/test/index.html`과
   `build/test-results/test/`에 있다. 필터 실행 후에는 해당 실행 결과만 남을 수 있다.
   Spring의 failure threshold는 앞선 컨텍스트 로드 실패부터 확인한다.
2. Docker 상태, JDK 21의 `jdeps`, 현재 셸의 `node --version`, Bash와 임시 경로를 확인한다.
   새 환경에서는 캐시가 준비되기 전까지 Gradle 오프라인 실행이 실패할 수 있다.
3. 기존 문제·환경 문제·신규 회귀를 구분한다. 원인 수정 후 실패한 검사와 전체 빌드를 순서대로 실행한다.
   같은 실패가 반복되면 원인과 대안을 기록한다. 건너뜀·캐시 사용과 실제 재실행을 구분한다.
4. 되돌릴 때는 작업 전후 차이를 확인하고 승인된 변경만 단위별로 복원한다.
   Gradle 연동 전으로 돌아가면 위 세 검사를 개별 실행한다. 스킬은 해당 폴더 단위로,
   선택 측정은 명령 사용을 중단해 분리할 수 있다. 다른 작업과 로컬 이력은 보존한다.

## AI와 협업하기

[공통 규칙](../AGENTS.md)이 설계·승인·완료 기준이다. 개발자가 중요한 결정을 내리고
단일 에이전트가 관련 코드와 테스트를 확인해 구현·검증한다. 작업 크기보다 위험을 우선한다.
문구 수정은 간단히 보고하고, 일반 기능은 영향과 핵심 흐름을 설명한다. 여러 기능의 설계는 구현 전에
협의한다. 권한·개인정보·DB 변경은 실패·복구 계획과 승인 후 진행하고 별도 검증 및 개발자 확인을 거친다.
중요한 결정을 바꿀 때는 기존 이유를 확인하고 재협의한다.

Codex는 저장소의 `.agents/skills/<이름>/SKILL.md`를 탐색한다. 필요한 스킬을 선택하거나
이름을 직접 지정한다. 같은 이름의 전역 복사본은 만들지 않는다.

| 업무 | 요청 예시 |
|---|---|
| [백엔드](../.agents/skills/ssams-backend/SKILL.md) | “$ssams-backend 인터벌 재전송을 직접 구현해 볼게. 코드는 바꾸지 말고 두 요청의 잠금 순서와 롤백을 설명해 줘.” |
| [화면](../.agents/skills/ssams-frontend/SKILL.md) | “$ssams-frontend 학부모 일정에서 긴 영어 제목이 잘리는 문제를 고치고 모바일 화면 확인 범위를 알려 줘.” |
| [검증](../.agents/skills/ssams-test/SKILL.md) | “$ssams-test 타인의 자녀 번호로 공지 사진을 요청하는 경우를 찾아 기존 테스트가 빠뜨린 조건만 보완해 줘.” |

업무 절차는 해당 스킬 한 곳에서 갱신한다. YAML의 name과 description, 실제 검색 여부,
대표 요청과 무관한 요청의 선택 결과를 점검한다. 반복 사용이 없거나 역할이 겹치면 통합·제거를 제안한다.

## 선택형 작업 측정

한 작업 트리에서 한 작업씩 측정한다. 일반 Gradle 실행은 기록하지 않는다.
측정할 때만 아래처럼 같은 Gradle 작업을 Node로 실행한다. 실제 종료 코드는 유지된다.

```bash
node scripts/metrics.cjs start backend normal
node scripts/metrics.cjs test --tests '*ChildRegistrationServiceIntegrationTest'
node scripts/metrics.cjs build
node scripts/metrics.cjs finish none 0 0
```

- 시작 시 유형은 `backend|frontend|test|mixed|docs`, 위험도는 `simple|normal|complex|high` 중 선택한다.
- `test`, `jsTest`, `backupTest` 중 최초 실행과 최초 `build`의 성공 여부를 구분한다. 결과는 명령 단위이며
  Gradle의 최신 상태 판정도 성공에 포함된다. 검증 시간은 밀리초, 시작부터 종료까지 대기 포함 경과 시간은 초다.
- 종료 인자는 실패 원인(`none|code|test|environment|requirements|mixed|unknown`), 실패 후 구현을
  고친 횟수, 오류·누락에 대한 개발자 수정 요청 횟수 순서다. 단순 재실행, 학습 질문과 설계 협의는 제외한다.
  모르면 인자를 생략한다. 중단한 작업도 `finish`로 닫을 수 있으며 미실행은 성공으로 간주하지 않는다.
- Git 제외 경로 `.ssams-local/active.json`에서 진행하고 종료 시 `metrics.jsonl`에 한 줄을 남긴다.
  명령 인자·로그·코드·대화는 수집하지 않는다. 미측정 횟수·토큰·비용은 `null`이다.
- 같은 유형과 위험도에서 최초 통과율(미실행 제외), 소요 시간 중앙값, 재작업 원인을 비교한다.
  반복 실패는 재현 후 회귀 테스트·검사·스킬 중 가장 작은 개선을 제안하고 승인 후 같은 기준으로 비교한다.
