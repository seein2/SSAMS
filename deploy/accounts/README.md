# 관리자·강사 계정 직접 생성

첫 관리자와 추가 강사는 운영자가 DB에 직접 등록합니다. 공개 가입이나 직원 초대 화면은 없습니다.
이 절차는 계정 한 개를 추가하며, 기존 계정·비밀번호·세션을 변경하지 않습니다.

관리자 1개와 강사 1개를 공유하는 운영도 가능합니다. 계정을 공유하면 누가 입력했는지 구분할 수 없고,
사용자 한 명만 접근을 중지할 수 없습니다. 개인별 계정을 쓰기로 하면 서로 다른 아이디로 같은 절차를 반복하면 됩니다.

## 권한과 화면

| 역할 | 메뉴 | 가능한 작업 |
| --- | --- | --- |
| `ADMIN` | 홈·학생·일정·기록·공지 | 학생·학부모 연결 관리, 전체 수업·이벤트·휴무 편성, 전체 출석 처리, 수영·인터벌 기록 입력·수정·삭제, 공지 작성·수정·삭제 |
| `COACH` | 홈·일정·기록·공지 | 전체 수업·이벤트·휴무 조회, 전체 학생 출석 처리, 전체 수영·인터벌 기록 조회·입력·수정, 전체 공지·사진 조회 |

강사는 수업 편성, 학생·학부모 관리, 공지 작성·수정·삭제 및 수영·인터벌 기록 삭제를 할 수 없습니다.
담당 강사별 조회 제한은 없으며 수영장 전체 자료를 함께 사용합니다. 학부모의 기존 자녀 접근 제한은 유지됩니다.

## 1. 비밀번호 해시 생성 — 개발 PC

**배포할 버전의 저장소와 JDK 21 이상이 있는 개발 PC의 터미널**에서 실행합니다.
운영 서버에 Java·Gradle을 추가 설치할 필요는 없습니다. 최초 실행에는 Gradle과 의존성 다운로드가 필요할 수 있습니다.

```bash
bash deploy/accounts/hash-password.sh
```

새 비밀번호를 두 번 입력합니다. 입력은 화면에 표시되지 않으며, 일치할 때만 `{bcrypt}`로 시작하는 해시를 출력합니다.
애플리케이션과 같은 `PasswordEncoderFactories.createDelegatingPasswordEncoder()`를 사용하고 생성된 해시도 대조합니다.
비밀번호는 공백만 사용할 수 없고 **유니코드 문자 10개 이상, UTF-8 72바이트 이하**여야 합니다. 한글·이모지는 여러 바이트입니다.

비밀번호를 명령 인자·환경변수·스크립트·임시 파일에 넣지 않습니다. 도구는 인자와 입출력 파이프를 거부하며,
임시 파일에는 고정 Java 소스와 라이브러리 경로만 쓰고 종료 시 정리합니다. 터미널 세션 녹화는 끄고
출력한 해시도 채팅·Git·공유 로그에 올리지 않습니다. 원문 비밀번호는 해당 계정 사용자에게 직접 전달합니다.

## 2. MySQL 접속 — 운영 서버

배포 앱이 정상 기동하여 Flyway 테이블이 생성된 후 실행합니다. SSAMS 저장소 루트에서 접속합니다.

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml \
  exec -e MYSQL_HISTFILE=/dev/null mysql \
  mysql --user=ssams --password --database=ssams --default-character-set=utf8mb4 --histignore='*'
```

`Enter password:`에는 운영 설정의 `MYSQL_PASSWORD`를 입력합니다. 새 계정 비밀번호와는 다른 DB 접속 비밀번호입니다.
비밀번호를 `--password=...` 인자로 넣지 않습니다. SQL은 이 MySQL 프롬프트에서 직접 실행하며 셸에 붙여 넣지 않습니다.
클라이언트 명령 이력 저장은 끄지만, 운영 DB 자체의 감사·일반 로그 정책은 그대로 적용됩니다. SQL에는 원문 비밀번호를 넣지 않습니다.

## 3. 한 계정 추가

아래 네 값을 실제 값으로 바꿉니다. `@staff_role`은 대문자 `ADMIN` 또는 `COACH`만 허용합니다.
아이디는 기존 가입 규칙에 맞춰 영문 소문자·숫자·마침표·밑줄·하이픈으로 4~50자, 이름은 1~100자로 지정합니다.
작은따옴표가 있는 이름은 SQL 문자열에서 두 번 써서 이스케이프합니다(예: `O''Neil`).
`@staff_hash`에는 1단계에서 출력한 **`{bcrypt}` 접두사를 포함한 전체 해시**를 붙입니다.

```sql
SET @staff_role = 'COACH';
SET @staff_login = 'coach01';
SET @staff_name = '강사';
SET @staff_hash = '여기에 생성한 전체 해시를 붙여 넣기';

START TRANSACTION;

INSERT INTO app_user (
    role, login_id, password_hash, name, phone, email,
    preferred_lang, status, created_at, updated_at
)
SELECT @staff_role, @staff_login, @staff_hash, TRIM(@staff_name), NULL, NULL,
       'ko', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
WHERE BINARY @staff_role IN ('ADMIN', 'COACH')
  AND REGEXP_LIKE(@staff_login, '^[a-z0-9._-]{4,50}$', 'c')
  AND CHAR_LENGTH(TRIM(@staff_name)) BETWEEN 1 AND 100
  AND REGEXP_LIKE(@staff_hash, '^[{]bcrypt[}][$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}$', 'c');

SELECT ROW_COUNT() AS inserted_accounts;
SELECT id, role, login_id, name, status, preferred_lang, created_at, updated_at
FROM app_user WHERE login_id = @staff_login;
```

`inserted_accounts`가 **1이고 조회한 계정 정보가 맞을 때만** 다음 명령으로 확정합니다.
기존 아이디가 있으면 DB의 `uk_app_user_login_id` 고유 제약이 중복 오류로 차단합니다.
역할·아이디·이름·해시 입력 조건이 틀리면 0행이며 생성되지 않습니다.
삽입 대상 테이블을 하위 질의로 다시 조회하지 않고 고유 제약을 사용합니다.
[MySQL 8.4 INSERT ... SELECT 제한](https://dev.mysql.com/doc/refman/8.4/en/insert-select.html)

```sql
COMMIT;
```

0행이거나 오류가 발생했거나 내용이 다르면 `ROLLBACK;`을 실행하고 입력을 확인합니다.
기존 계정을 덮어쓰는 `REPLACE` 또는 `ON DUPLICATE KEY UPDATE`는 사용하지 않습니다.
추가 계정은 새로운 아이디와 해당 계정의 해시로 1~3단계를 반복합니다. 작업 후 `exit`로 MySQL을 종료합니다.

## 4. 로그인 확인

운영 HTTPS 로그인 화면에서 새 계정으로 로그인합니다. 관리자는 `/admin`, 강사는 `/coach`로 이동합니다.
강사는 네 메뉴에서 전체 자료가 보이고, 수업 편성·공지 작성·기록 삭제 버튼은 보이지 않는지 확인합니다.

아이디·비밀번호 분실 복구는 별도 작업 **#72**의 범위입니다. DB에서 비밀번호·역할·상태를 수정하는 것만으로
이미 로그인한 세션이 즉시 종료되지는 않습니다. 이 문서의 신규 생성 절차를 비밀번호 초기화나 즉시 접근 회수 절차로 사용하지 않습니다.
