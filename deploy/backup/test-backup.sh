#!/usr/bin/env bash
# Bash 3.2 호환 회귀 테스트. 서버·SSH 키·기존 백업에 접근하지 않는다.
set -euo pipefail
umask 077

ssams_script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
ssams_fixture=$(mktemp -d /tmp/ssams-backup-test.XXXXXXXX)
cleanup() {
    ssams_status=$?
    trap - EXIT
    # 이 테스트가 방금 만든 고유한 fixture만 정리한다.
    [[ $ssams_fixture == /tmp/ssams-backup-test.* && -d $ssams_fixture ]] && rm -rf -- "$ssams_fixture"
    exit "$ssams_status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

ssams_bin="$ssams_fixture/bin"
mkdir -m 700 -- "$ssams_bin"
MOCK_REAL_SHASUM=$(command -v shasum)
export MOCK_REAL_SHASUM
ssams_test_count=0
fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
pass() { ssams_test_count=$((ssams_test_count + 1)); printf 'PASS: %s\n' "$*"; }

# Fixture 생성용 heredoc이다. 프로덕션 스크립트나 사용자 설정은 수정하지 않는다.
cat > "$ssams_bin/ssh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
ssams_exit=false
ssams_master=false
ssams_last=''
for ssams_arg in "$@"; do
    [[ $ssams_arg != exit ]] || ssams_exit=true
    [[ $ssams_arg != -fN ]] || ssams_master=true
    ssams_last=$ssams_arg
done
[[ $ssams_exit != true ]] || exit 0
if [[ $ssams_master == true ]]; then
    [[ ${MOCK_FAILURE:-} != ssh ]] || exit 255
    exit 0
fi
[[ $ssams_last == 'bash -s -- '* ]] || exit 97
if [[ ${MOCK_FAILURE:-} == transfer && $ssams_last == *"'dump'"* ]]; then
    cat > /dev/null
    printf 'incomplete transfer\n' | gzip -c
    exit 255
fi
# OpenSSH와 마찬가지로 하나로 합쳐진 명령을 원격 셸에서 다시 해석한다.
exec bash -c "$ssams_last"
MOCK

cat > "$ssams_bin/sudo" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
[[ ${1:-} == -n && ${2:-} == docker ]] || exit 96
shift
exec "$@"
MOCK

cat > "$ssams_bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
[[ $# -ge 12 && $1 == compose && $2 == --project-name && $3 == ssams ]] || exit 95
[[ $4 == --env-file && $5 == "$MOCK_EXPECT_ENV" && $6 == -f && $7 == "$MOCK_EXPECT_COMPOSE" ]] || exit 94
[[ $8 == exec && $9 == -T && ${10} == mysql ]] || exit 93
shift 10
# 합성 데이터만 사용한다. 실제 컨테이너나 DB에 접근할 경로는 없다.
export MYSQL_DATABASE=ssams MYSQL_USER=fixture MYSQL_PASSWORD=fixture-password
exec "$@"
MOCK

cat > "$ssams_bin/mysql" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
[[ ${MOCK_FAILURE:-} != check ]] || exit 1
printf '%s\n' "$MOCK_CHECK"
MOCK

cat > "$ssams_bin/mysqldump" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' '-- Synthetic backup fixture; no user records.' 'CREATE TABLE sample (id INT);'
[[ ${MOCK_FAILURE:-} != dump ]] || exit 1
MOCK

cat > "$ssams_bin/gpg" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
ssams_decrypt=false
ssams_output=''
ssams_input=''
while [[ $# -gt 0 ]]; do
    case $1 in
        --decrypt) ssams_decrypt=true; ssams_input=$2; shift 2 ;;
        --output) ssams_output=$2; shift 2 ;;
        *) shift ;;
    esac
done
if [[ $ssams_decrypt == true ]]; then
    [[ ${MOCK_FAILURE:-} != decrypt ]] || exit 2
    exec cat -- "$ssams_input"
fi
[[ -n $ssams_output ]] || exit 92
cat > "$ssams_output"
if [[ ${MOCK_FAILURE:-} == gzip ]]; then
    printf 'not a gzip stream\n' > "$ssams_output"
fi
[[ ${MOCK_FAILURE:-} != encrypt ]] || exit 2
MOCK

cat > "$ssams_bin/tty" <<'MOCK'
#!/usr/bin/env bash
printf '/dev/null\n'
MOCK

cat > "$ssams_bin/shasum" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
[[ ${MOCK_FAILURE:-} != checksum ]] || exit 1
exec "$MOCK_REAL_SHASUM" "$@"
MOCK

cat > "$ssams_bin/date" <<'MOCK'
#!/usr/bin/env bash
# 동일 초에 실행해도 실행 폴더가 충돌하지 않는지 검증하기 위해 고정한다.
printf '20260909T000000Z\n'
MOCK

chmod 700 "$ssams_bin"/*
PATH="$ssams_bin:$PATH"
export PATH

begin_case() {
    ssams_case_dir="$ssams_fixture/$1"
    mkdir -m 700 -- "$ssams_case_dir"
    MOCK_EXPECT_ENV="$ssams_case_dir/deploy.env"
    MOCK_EXPECT_COMPOSE="$ssams_case_dir/compose.yaml"
    BACKUP_DIR="$ssams_case_dir/backups"
    ssams_config="$ssams_case_dir/backup.conf"
    ssams_log="$ssams_case_dir/output.log"
    MOCK_FAILURE=''
    MOCK_CHECK=$'ssams\t21\t0\t0\t0'
    export MOCK_EXPECT_ENV MOCK_EXPECT_COMPOSE MOCK_FAILURE MOCK_CHECK
    : > "$MOCK_EXPECT_ENV"
    : > "$MOCK_EXPECT_COMPOSE"
    write_config
}

write_config() {
    printf '%s\n' \
        'ENVIRONMENT=test' \
        'SSH_HOST=fixture@127.0.0.1' \
        'SSH_PORT=22' \
        'SSH_IDENTITY_FILE=' \
        "REMOTE_ENV_FILE=$MOCK_EXPECT_ENV" \
        "REMOTE_COMPOSE_FILE=$MOCK_EXPECT_COMPOSE" \
        'COMPOSE_PROJECT=ssams' \
        'MYSQL_SERVICE=mysql' \
        'EXPECTED_DATABASE=ssams' \
        "BACKUP_DIR=$BACKUP_DIR" > "$ssams_config"
}

run_backup() {
    bash "$ssams_script_dir/ssams-backup.sh" --config "$ssams_config" > "$ssams_log" 2>&1
}

expect_failure() {
    if run_backup; then
        fail '실패해야 하는 백업 명령이 성공했습니다.'
    fi
    shopt -s nullglob
    ssams_completed=("$BACKUP_DIR"/*/*.sql.gz.gpg)
    ssams_checksums=("$BACKUP_DIR"/*/*.sha256)
    [[ ${#ssams_completed[@]} == 0 && ${#ssams_checksums[@]} == 0 ]] || fail '실패한 실행에 완료 파일이 생겼습니다.'
    shopt -u nullglob
}

permissions() {
    if [[ $(uname -s) == Darwin ]]; then
        stat -f '%Lp' "$1"
    else
        stat -c '%a' "$1"
    fi
}

# given: 정상적인 InnoDB DB와 앞서 보관한 별도 백업 파일이 있다.
begin_case success
mkdir -m 700 -- "$BACKUP_DIR"
printf 'preserved backup\n' > "$BACKUP_DIR/earlier.sql.gz.gpg"
ssams_existing_sha=$(shasum -a 256 "$BACKUP_DIR/earlier.sql.gz.gpg")
# when: 같은 시각으로 고정된 백업을 두 번 실행한다.
run_backup || { sed -n 'p' "$ssams_log" >&2; fail '첫 번째 정상 백업이 실패했습니다.'; }
run_backup || { sed -n 'p' "$ssams_log" >&2; fail '두 번째 정상 백업이 실패했습니다.'; }
# then: 각각의 비공개 폴더에 완성 파일과 유효한 체크섬이 생기며 이전 백업은 보존된다.
ssams_completed=("$BACKUP_DIR"/*/*.sql.gz.gpg)
[[ ${#ssams_completed[@]} == 2 ]] || fail '동일 시각의 백업 두 개가 각각 보존되지 않았습니다.'
for ssams_file in "${ssams_completed[@]}"; do
    [[ -f $ssams_file.sha256 ]] || fail '체크섬 파일이 없습니다.'
    [[ $(permissions "$ssams_file") == 600 && $(permissions "$ssams_file.sha256") == 600 ]] || fail '완료 파일의 권한이 600이 아닙니다.'
    [[ $(permissions "$(dirname "$ssams_file")") == 700 ]] || fail '실행 폴더의 권한이 700이 아닙니다.'
    (cd -- "$(dirname "$ssams_file")" && shasum -a 256 --check "$(basename "$ssams_file").sha256" >/dev/null)
    [[ ! -e $ssams_file.partial ]] || fail '성공한 실행에 .partial이 남았습니다.'
done
[[ $(shasum -a 256 "$BACKUP_DIR/earlier.sql.gz.gpg") == "$ssams_existing_sha" ]] || fail '기존 백업이 변경됐습니다.'
pass '정상 백업·SHA-256·비공개 권한·같은 시각 충돌 방지·기존 파일 보존'

for ssams_failure in ssh check transfer dump encrypt decrypt gzip checksum; do
    # given: 연결·검사·전송·덤프·암호화·복호화·압축·체크섬 중 한 단계만 실패한다.
    begin_case "failure-$ssams_failure"
    MOCK_FAILURE=$ssams_failure
    # when: 해당 장애 조건에서 백업 전체 흐름을 실행한다.
    expect_failure
    # then: 실패 상태를 반환하고 완료된 백업이나 체크섬을 만들지 않는다.
    pass "$ssams_failure 실패 시 완료 파일 미생성"
done

for ssams_invalid in unknown duplicate; do
    # given: 알 수 없는 설정 또는 중복된 필수 설정이 들어 있다.
    begin_case "config-$ssams_invalid"
    if [[ $ssams_invalid == unknown ]]; then
        printf '%s\n' 'UNSUPPORTED=value' >> "$ssams_config"
    else
        printf '%s\n' 'SSH_PORT=22' >> "$ssams_config"
    fi
    # when: 해당 설정으로 백업을 실행한다.
    expect_failure
    # then: 설정을 거부하고 백업 파일을 만들지 않는다.
    pass "$ssams_invalid 설정 거부"
done

# given: 공백·작은따옴표·명령 치환 표현이 포함된 실제 fixture 경로를 설정한다.
begin_case quoting
ssams_special="$ssams_case_dir/remote's \$(touch INJECTION)"
mkdir -m 700 -- "$ssams_special"
MOCK_EXPECT_ENV="$ssams_special/deploy.env"
MOCK_EXPECT_COMPOSE="$ssams_special/compose.yaml"
: > "$MOCK_EXPECT_ENV"
: > "$MOCK_EXPECT_COMPOSE"
write_config
# when: 설정을 읽고 SSH의 셸 재해석까지 포함한 원격 helper를 실행한다.
(cd -- "$ssams_case_dir" && run_backup) || { sed -n 'p' "$ssams_log" >&2; fail '특수문자 경로 백업이 실패했습니다.'; }
# then: 경로가 Docker에 원문 그대로 전달되고 명령 치환은 실행되지 않는다.
[[ ! -e $ssams_case_dir/INJECTION ]] || fail '설정의 명령 치환이 실행됐습니다.'
ssams_completed=("$BACKUP_DIR"/*/*.sql.gz.gpg)
[[ ${#ssams_completed[@]} == 1 && -f ${ssams_completed[0]} ]] || fail '안전하게 인용된 경로로 백업을 완료하지 못했습니다.'
pass '설정을 실행하지 않고 원격 경로의 공백·작은따옴표·명령 치환 표현 보존'

for ssams_invalid in wrong-db empty non-innodb routines events malformed; do
    # given: DB 식별·테이블 수·스토리지 엔진·루틴·이벤트 중 안전 조건이 맞지 않는다.
    begin_case "database-$ssams_invalid"
    case $ssams_invalid in
        wrong-db) MOCK_CHECK=$'another\t21\t0\t0\t0' ;;
        empty) MOCK_CHECK=$'ssams\t0\t0\t0\t0' ;;
        non-innodb) MOCK_CHECK=$'ssams\t21\t1\t0\t0' ;;
        routines) MOCK_CHECK=$'ssams\t21\t0\t1\t0' ;;
        events) MOCK_CHECK=$'ssams\t21\t0\t0\t1' ;;
        malformed) MOCK_CHECK=$'ssams\tunknown\t0\t0\t0' ;;
    esac
    # when: 실제 원격 helper의 사전 검사까지 실행한다.
    expect_failure
    # then: 안전하지 않거나 식별할 수 없는 DB 백업을 거부한다.
    pass "$ssams_invalid DB 사전 검사 거부"
done

# given: 생성할 설정 파일이 아직 없다.
begin_case init
ssams_initial_config="$ssams_case_dir/new/backup.conf"
# when: 같은 설정 경로에 초기화를 두 번 요청한다.
bash "$ssams_script_dir/ssams-backup.sh" --init --config "$ssams_initial_config" > "$ssams_log" 2>&1
ssams_initial_sha=$(shasum -a 256 "$ssams_initial_config")
if bash "$ssams_script_dir/ssams-backup.sh" --init --config "$ssams_initial_config" >> "$ssams_log" 2>&1; then
    fail '초기화가 기존 설정을 덮어썼습니다.'
fi
# then: 비공개 설정을 한 번만 만들고 두 번째 요청은 원본을 보존하며 실패한다.
[[ $(permissions "$ssams_initial_config") == 600 ]] || fail '초기 설정 파일의 권한이 600이 아닙니다.'
[[ $(shasum -a 256 "$ssams_initial_config") == "$ssams_initial_sha" ]] || fail '초기 설정이 변경됐습니다.'
pass '설정 초기화 권한·덮어쓰기 방지'

# given: 정상 DB를 가리키는 설정과 암호화에 실패하도록 구성한 GPG 대역이 있다.
begin_case check-only
MOCK_FAILURE=encrypt
# when: 백업 생성 없이 사전 검사만 요청한다.
bash "$ssams_script_dir/ssams-backup.sh" --check --config "$ssams_config" > "$ssams_log" 2>&1
# then: GPG를 실행하지 않고 DB 검사에 성공하며 백업 폴더를 만들지 않는다.
[[ ! -e $BACKUP_DIR ]] || fail '사전 검사만 요청했는데 백업 폴더가 생겼습니다.'
pass '연결·DB 검사 전용 모드는 백업 파일 미생성'

# given: 별도 설정 파일 없이 도움말만 확인한다.
begin_case help
# when: 도움말 출력을 요청한다.
bash "$ssams_script_dir/ssams-backup.sh" --help > "$ssams_log" 2>&1
# then: Bash 3.2에서도 오류 없이 도움말을 출력한다.
[[ -s $ssams_log ]] || fail '도움말 출력이 없습니다.'
pass '설정이나 연결 없이 도움말 출력'

printf '\n모든 백업 회귀 테스트 통과: %s개 (합성 데이터·가짜 SSH/GPG/MySQL 사용)\n' "$ssams_test_count"
