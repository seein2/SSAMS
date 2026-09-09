# Mac에서 SSAMS DB 백업하기

Mac 터미널에서 `ssams-backup` 한 번으로 서버 DB를 로컬 PC에 보관하는 **수동 백업**입니다.
백업 암호는 실행할 때 직접 입력하며, 스크립트나 설정 파일에 저장하지 않습니다.

서버에서 MySQL 덤프를 gzip으로 압축하고, **암호화된 SSH 연결로 받아 Mac에서 즉시 GPG로 암호화**합니다.
서버에서 암호화 파일을 만든 뒤 SCP로 복사하던 수동 절차와 전송 방식은 다릅니다.
SQL이나 압축된 평문 덤프를 중간 파일로 저장하지 않고, 서버에 백업 파일도 남기지 않습니다.
Mac에는 AES256으로 암호화된 `.sql.gz.gpg` 파일과 검사값을 기록한 `.sha256` 파일을 저장합니다.

## 처음 한 번 준비

Mac에는 Bash, OpenSSH, gzip, shasum과 GnuPG가 필요합니다. GnuPG가 없다면 `brew install gnupg`로 설치합니다.
서버에는 Bash, gzip, Docker Compose와 실행 중인 MySQL이 필요합니다.
현재 OCI Ubuntu 구성처럼 SSH 사용자가 `sudo -n docker compose ...`를 실행할 수 있어야 합니다.
불가능하면 실패하며, 스크립트가 sudo 권한을 추가하거나 보안 정책을 바꾸지는 않습니다.

저장소에서 직접 쓸 때는 SSAMS 저장소 최상위 폴더에서 아래 명령으로 설정 파일을 만듭니다.
기존 설정은 덮어쓰지 않습니다.

```bash
bash deploy/backup/ssams-backup.sh --init
```

`~/.config/ssams/backup.conf`를 편집합니다. `backup.conf.example`에 각 항목이 설명되어 있습니다.
예제의 `your-server.example`과 `YOUR_MAC_USER`는 실제 서버 주소와 Mac 사용자 이름으로 바꿔야 합니다.

- `SSH_HOST`, `SSH_PORT`, `SSH_IDENTITY_FILE`: 평소 서버에 SSH 접속할 때 쓰는 주소·포트·키 경로입니다.
- `REMOTE_ENV_FILE`, `REMOTE_COMPOSE_FILE`: **서버에 있는** 설정 파일의 절대 경로입니다.
- `COMPOSE_PROJECT`, `MYSQL_SERVICE`: 현재는 각각 `ssams`, `mysql`입니다.
- `EXPECTED_DATABASE`: 현재는 `ssams`입니다. 실제 연결 DB와 다르면 중단합니다.
- `ENVIRONMENT`: 파일 이름의 표식입니다. 지금은 `test`, 운영 전환 후에는 `prod`로 바꿉니다.
- `BACKUP_DIR`: **Mac에 있는** 백업 저장 폴더의 절대 경로입니다. 예: `/Users/YOUR_MAC_USER/SSAMS-backups`.

설정은 `KEY=VALUE` 형식이며 `source`로 실행하지 않습니다. 값에 따옴표를 붙이거나 `~`, `$HOME`를 쓰지 말고
절대 경로를 그대로 적습니다. 경로에 공백은 있어도 됩니다. DB 비밀번호와 백업 암호는 여기에 적지 않습니다.
DB 인증 정보는 기존 MySQL 컨테이너 안에서만 참조합니다. 실제 설정 파일은 Git에 올리지 않습니다.

## 매번 실행

설치된 명령이 있는 경우:

```bash
ssams-backup
```

Mac에 설치된 실행 파일들은 `~/.local/share/ssams-backup/`에, 실행 명령은 `~/.local/bin/ssams-backup`에 있습니다.
이 설치 사본은 저장소의 브랜치를 바꿔도 유지됩니다. 이후 스크립트를 개선하면 설치 사본도 갱신해야 합니다.

설치하지 않았으면 저장소의 스크립트를 직접 실행해도 같습니다.

```bash
bash deploy/backup/ssams-backup.sh
```

1. 표시된 서버 주소·환경·DB를 확인합니다. 처음 SSH 연결이라면 서버의 호스트 키 지문을 확인해야 합니다.
2. SSH 키에 암호가 있으면 먼저 입력합니다. 그 다음 백업용 암호를 입력합니다.
3. 백업 암호는 저장 시 두 번, 복호화·압축 검증 시 한 번 입력합니다. 이 암호가 없으면 복구할 수 없습니다.
4. 마지막에 **`백업 완료:`**가 나오면 표시된 폴더를 확인합니다.

백업을 만들지 않고 접속 정보와 DB 상태만 확인하려면 `ssams-backup --check`를 실행합니다.

각 실행은 UTC 시각과 난수로 구분한 새 폴더를 만듭니다. 폴더 권한은 700, 파일 권한은 600입니다.
파일 이름은 `ssams-test-20260909T140000Z.sql.gz.gpg` 형태이며, 같은 폴더의 `.sha256`에 검사값을 저장합니다.
기존 수동 백업과 이전 실행의 파일은 삭제하거나 덮어쓰지 않습니다.

완료된 백업마다 파일이 두 개 생기는 것은 정상입니다.

- `*.sql.gz.gpg`: 압축·암호화된 실제 DB 백업입니다. 복원에 사용하는 파일입니다.
- `*.sql.gz.gpg.sha256`: 위 파일의 SHA-256 검사값과 파일 이름만 담은 작은 텍스트 파일입니다.
  DB 데이터나 암호가 아니며, 나중에 파일이 손상되거나 바뀌었는지 비교할 때 사용합니다.

앞선 수동 절차는 검사값을 화면에만 출력했지만, 스크립트는 재검사를 위해 별도 파일로 보관합니다.
복원 데이터는 `.gpg` 안에 있지만, 두 파일을 함께 보관하는 것을 권장합니다.
검사값은 암호를 대신하지 않으며, 파일과 검사값이 함께 바뀌는 공격까지 막는 전자서명도 아닙니다.

연결 끊김, 덤프 실패, 암호 입력 취소, 잘못된 암호 또는 검사 실패에서는 완료 메시지가 나오지 않습니다.
`.partial`은 **완료되지 않은 파일**이므로 복구용 백업으로 취급하지 말고, 오류를 해결한 뒤 다시 실행합니다.
실패 파일도 자동 삭제하지 않으므로 나중에 정확한 경로를 확인해 수동 정리합니다.

## 테스트 DB에서 운영 DB로 바꿀 때

스크립트는 DB 안에 설치되는 것이 아니라 Mac에 있는 파일이므로, **같은 서버의 DB 데이터를 초기화해도 유지됩니다.**
같은 DB 이름·서버 경로를 계속 사용한다면 `ENVIRONMENT=prod`로 표식만 바꾸면 됩니다.
서버 주소, DB 이름, Compose 프로젝트나 파일 경로가 달라지면 해당 설정도 바꿉니다.
`ENVIRONMENT`를 바꾸는 것만으로 접속 대상 DB가 바뀌지는 않습니다.

테스트와 운영을 동시에 유지한다면 설정 파일을 따로 만들고 원하는 것을 지정합니다.

```bash
ssams-backup --config "$HOME/.config/ssams/backup-prod.conf"
```

운영 전환 직후 새 백업을 한 번 만들고, 별도의 임시 MySQL에 복원해 확인합니다.
이 스크립트에는 DB 초기화나 복원 명령이 없으며 서버의 컨테이너·볼륨도 변경하지 않습니다.

## 백업의 범위와 한계

- 선택한 DB의 테이블 구조·데이터·트리거를 덤프합니다. MySQL 서버 사용자·권한, `deploy.env`, SSH 키, TLS 인증서는 포함하지 않습니다.
- 요청한 대로 **OCI 사진은 백업하지 않습니다.** DB에 사진 정보가 남아 있어도 없어진 실제 사진은 DB 복원으로 되살릴 수 없습니다.
- 현재 InnoDB 테이블에 대한 `--single-transaction` 백업입니다. 일반적인 데이터 입력 중에는 사용할 수 있지만,
  **백업 중 배포/Flyway 마이그레이션이나 CREATE/ALTER/DROP/TRUNCATE 같은 테이블 변경은 하지 않습니다.**
- 빈 DB, 다른 DB 이름, 비-InnoDB 테이블, 루틴 또는 DB 이벤트가 발견되면 중단합니다. 이런 구조가 추가되면 백업 범위를 재검토해야 합니다.
- 암호화·gzip·SHA-256 검사는 실제 MySQL 복원 시험과 다릅니다. 중요한 스키마 변경 뒤와 정기 점검 때 별도 DB에 복원해 확인합니다.
  덤프는 대상 DB를 직접 선택해 복원해야 하며, **기존 운영 DB에 시험 복원하지 않습니다.**
- 복원 시험에서 앱을 운영 OCI 버킷에 연결해 시작하지 않습니다. 복원된 삭제 대기 데이터가 실제 사진 삭제로 이어질 수 있습니다.
- 자동 예약, 보관 기간 만료 삭제, Google Drive 업로드는 하지 않습니다. Mac에서 실행하지 않은 날에는 새 백업이 생기지 않습니다.
- 암호화 파일이라도 PC 고장·분실에 대비한 별도 사본은 필요합니다. 암호는 파일과 분리해 비밀번호 관리자 등에 보관합니다.

## 개발자 검증

```bash
bash -n deploy/backup/ssams-backup.sh deploy/backup/mysql-dump.sh
bash deploy/backup/test-backup.sh
./gradlew build
```

회귀 테스트는 격리된 가짜 SSH·DB·GPG 명령으로 성공/실패 처리를 검사하며 실제 서버나 기존 백업에 접속하지 않습니다.
실제 GPG 암호 입력과 서버 연결 확인은 별도로 수행합니다.

참고: [OpenSSH](https://man.openbsd.org/ssh), [MySQL 덤프](https://dev.mysql.com/doc/refman/8.4/en/mysqldump.html),
[GnuPG 옵션](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html).
