#!/usr/bin/env bash
# macOS 기본 Bash 3.2 호환. 서버가 압축한 DB를 SSH로 받아 로컬에서 암호화한다.
set -euo pipefail
umask 077

fail() { printf '백업 오류: %s\n' "$*" >&2; exit 1; }
ssams_script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
ssams_config_file="${HOME}/.config/ssams/backup.conf"
ssams_mode=backup
while [[ $# -gt 0 ]]; do
    case $1 in
        --config) [[ $# -ge 2 ]] || fail '--config 뒤에 설정 파일을 지정하세요.'; ssams_config_file=$2; shift 2 ;;
        --init) ssams_mode=init; shift ;;
        --check) ssams_mode=check; shift ;;
        --help|-h)
            printf '사용법: bash %s [--init | --check] [--config /절대/경로/backup.conf]\n' "$0"
            printf '처음에는 --init으로 설정을 만들고, SSH 접속 정보를 확인한 뒤 옵션 없이 실행합니다.\n'
            printf '%s\n' '--check는 서버 연결과 DB 사전 검사만 수행하고 백업 파일을 만들지 않습니다.'
            exit 0 ;;
        *) fail "알 수 없는 옵션: $1" ;;
    esac
done

[[ $ssams_config_file == /* ]] || fail '설정 파일은 절대 경로로 지정하세요.'
if [[ $ssams_mode == init ]]; then
    [[ ! -e $ssams_config_file && ! -L $ssams_config_file ]] || fail '기존 설정은 덮어쓰지 않습니다.'
    mkdir -p -- "$(dirname -- "$ssams_config_file")"
    # noclobber로 초기화가 겹치더라도 기존 설정을 덮어쓰지 않는다.
    (set -o noclobber; sed -n 'p' "$ssams_script_dir/backup.conf.example" > "$ssams_config_file")
    printf '설정 파일 생성: %s\nSSH_IDENTITY_FILE 등 접속 정보를 확인한 뒤 실행하세요.\n' "$ssams_config_file"
    exit 0
fi

[[ -f $ssams_config_file && -r $ssams_config_file ]] || fail '설정 파일이 없습니다. 먼저 --init을 실행하세요.'
# 설정을 source/eval하지 않는다. 경로의 공백은 그대로 보존하고 변수/명령어는 실행하지 않는다.
ssams_seen=' '
SSH_IDENTITY_FILE=''
while IFS= read -r ssams_line || [[ -n $ssams_line ]]; do
    [[ -z $ssams_line || $ssams_line == \#* ]] && continue
    [[ $ssams_line != *$'\r'* && $ssams_line == *=* ]] || fail '설정은 줄마다 KEY=VALUE 형식으로 작성하세요.'
    ssams_key=${ssams_line%%=*}
    ssams_value=${ssams_line#*=}
    case $ssams_key in
        ENVIRONMENT|SSH_HOST|SSH_PORT|SSH_IDENTITY_FILE|REMOTE_ENV_FILE|REMOTE_COMPOSE_FILE|COMPOSE_PROJECT|MYSQL_SERVICE|EXPECTED_DATABASE|BACKUP_DIR) ;;
        *) fail "알 수 없는 설정 항목: $ssams_key" ;;
    esac
    [[ $ssams_seen != *" $ssams_key "* ]] || fail "중복된 설정 항목: $ssams_key"
    ssams_seen="$ssams_seen$ssams_key "
    printf -v "$ssams_key" '%s' "$ssams_value"
done < "$ssams_config_file"

for ssams_key in ENVIRONMENT SSH_HOST SSH_PORT REMOTE_ENV_FILE REMOTE_COMPOSE_FILE COMPOSE_PROJECT MYSQL_SERVICE EXPECTED_DATABASE BACKUP_DIR; do
    [[ $ssams_seen == *" $ssams_key "* && -n ${!ssams_key} ]] || fail "설정 항목이 비어 있습니다: $ssams_key"
done
SSH_IDENTITY_FILE=${SSH_IDENTITY_FILE:-}
[[ $ENVIRONMENT =~ ^[a-z0-9][a-z0-9_-]*$ ]] || fail '환경 이름은 영문 소문자·숫자·하이픈·밑줄만 사용하세요.'
[[ $SSH_HOST =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.@-]*$ ]] || fail 'SSH_HOST에는 SSH 별명 또는 사용자@호스트만 입력하세요.'
[[ $SSH_PORT =~ ^[1-9][0-9]{0,4}$ && $SSH_PORT -le 65535 ]] || fail 'SSH 포트는 1~65535 사이 숫자여야 합니다.'
[[ $EXPECTED_DATABASE =~ ^[a-zA-Z0-9_]+$ ]] || fail 'DB 이름을 확인하세요.'
[[ $MYSQL_SERVICE =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]*$ ]] || fail 'MySQL 서비스 이름을 확인하세요.'
[[ $COMPOSE_PROJECT =~ ^[a-z0-9][a-z0-9_-]*$ ]] || fail 'Compose 프로젝트 이름을 확인하세요.'
[[ $BACKUP_DIR == /* && $REMOTE_ENV_FILE == /* && $REMOTE_COMPOSE_FILE == /* ]] || fail '파일과 폴더의 경로는 /로 시작하는 절대 경로여야 합니다.'
if [[ -n $SSH_IDENTITY_FILE ]]; then
    [[ $SSH_IDENTITY_FILE == /* && -f $SSH_IDENTITY_FILE && -r $SSH_IDENTITY_FILE ]] || fail 'SSH 키 파일의 절대 경로를 확인하세요.'
fi
for ssams_command in ssh gpg gzip shasum mktemp tty; do
    command -v "$ssams_command" >/dev/null || fail "필요한 명령을 찾을 수 없습니다: $ssams_command"
done
[[ -r $ssams_script_dir/mysql-dump.sh ]] || fail '함께 배포된 mysql-dump.sh가 없습니다.'
if [[ $ssams_mode == backup ]]; then
    GPG_TTY=$(tty) || fail '암호 입력이 가능한 Mac 터미널에서 직접 실행하세요.'
    export GPG_TTY
fi

ssams_socket_dir=''
ssams_run_dir=''
ssams_complete=false
ssams_ssh=()
cleanup() {
    ssams_status=$?
    trap - EXIT
    if [[ -n $ssams_socket_dir ]]; then
        # 다른 SSH 연결이 아니라 이 실행이 만든 마스터만 닫는다.
        ssh "${ssams_ssh[@]}" -O exit "$SSH_HOST" >/dev/null 2>&1 || true
        [[ ! -S $ssams_socket_dir/control ]] || rm -f -- "$ssams_socket_dir/control"
        rmdir -- "$ssams_socket_dir" 2>/dev/null || true
    fi
    if [[ $ssams_complete != true && -n $ssams_run_dir ]]; then
        printf '완료되지 않은 백업입니다. 검사되지 않은 .partial 파일을 사용하지 마세요: %s\n' "$ssams_run_dir" >&2
    fi
    exit "$ssams_status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

# macOS의 Unix 소켓 경로 제한을 피하기 위해 짧은 임시 경로를 사용한다.
ssams_socket_dir=$(mktemp -d /tmp/ssams-ssh.XXXXXXXX)
ssams_ssh=(-T -S "$ssams_socket_dir/control" -p "$SSH_PORT"
    -o ForwardAgent=no -o ForwardX11=no -o ClearAllForwardings=yes
    -o PermitLocalCommand=no -o RemoteCommand=none -o RequestTTY=no
    -o ConnectTimeout=15 -o ServerAliveInterval=15 -o ServerAliveCountMax=3)
if [[ -n $SSH_IDENTITY_FILE ]]; then
    ssams_ssh+=(-i "$SSH_IDENTITY_FILE" -o IdentitiesOnly=yes)
fi

printf '백업 대상: %s / %s / DB %s / Compose %s\n' "$ENVIRONMENT" "$SSH_HOST" "$EXPECTED_DATABASE" "$COMPOSE_PROJECT"
printf '백업 중에는 배포·DB 테이블 변경을 하지 마세요. 사진은 포함하지 않습니다.\n'
# SSH 인증을 GPG 암호 입력보다 먼저 끝낸다. 첫 연결의 호스트 키 확인은 생략하지 않는다.
ssh "${ssams_ssh[@]}" -o StrictHostKeyChecking=ask -o ControlMaster=yes \
    -o ControlPersist=60 -fN "$SSH_HOST" || fail 'SSH 연결에 실패했습니다. 같은 접속 정보로 직접 SSH 접속을 확인하세요.'

# ssh의 원격 인자는 다시 셸로 해석된다. 공백과 작은따옴표까지 POSIX 셸 방식으로 인용한다.
quote_remote() {
    ssams_quoted=${1//\'/\'\\\'\'}
    printf "'%s'" "$ssams_quoted"
}
remote() {
    ssams_remote_command="bash -s -- $(quote_remote "$1")"
    for ssams_arg in "$REMOTE_ENV_FILE" "$REMOTE_COMPOSE_FILE" "$MYSQL_SERVICE" "$EXPECTED_DATABASE" "$COMPOSE_PROJECT"; do
        ssams_remote_command="$ssams_remote_command $(quote_remote "$ssams_arg")"
    done
    ssh "${ssams_ssh[@]}" -o BatchMode=yes -o StrictHostKeyChecking=yes \
        -o ControlMaster=no "$SSH_HOST" "$ssams_remote_command" < "$ssams_script_dir/mysql-dump.sh"
}

remote check || fail '서버 사전 검사를 통과하지 못했습니다. 백업을 시작하지 않았습니다.'
if [[ $ssams_mode == check ]]; then
    printf '연결·DB 검사 완료. 백업 파일은 생성하지 않았습니다.\n'
    exit 0
fi
mkdir -p -- "$BACKUP_DIR"
ssams_stamp=$(date -u +%Y%m%dT%H%M%SZ)
ssams_run_dir=$(mktemp -d "$BACKUP_DIR/ssams-$ENVIRONMENT-$ssams_stamp.XXXXXXXX")
ssams_name="ssams-$ENVIRONMENT-$ssams_stamp.sql.gz.gpg"
ssams_partial="$ssams_run_dir/$ssams_name.partial"

printf '백업 암호를 입력하세요. 저장할 때 두 번, 검증할 때 한 번 입력합니다.\n'
if ! remote dump | gpg --symmetric --cipher-algo AES256 --compress-algo none \
    --no-symkey-cache --pinentry-mode ask --passphrase-repeat 1 --output "$ssams_partial"; then
    fail 'DB 추출·전송 또는 암호화가 실패했습니다. 완료된 백업을 만들지 않았습니다.'
fi
printf '복호화·압축 검사를 위해 같은 암호를 다시 입력하세요.\n'
if ! gpg --no-symkey-cache --pinentry-mode ask --decrypt "$ssams_partial" | gzip -t; then
    fail '암호 또는 압축 검사에 실패했습니다. 완료된 백업을 만들지 않았습니다.'
fi

# 체크섬 생성·검사도 끝나야 암호화 파일에서 .partial을 제거한다. 기존 백업은 건드리지 않는다.
(
    cd -- "$ssams_run_dir"
    ssams_digest=$(shasum -a 256 "$ssams_name.partial")
    ssams_digest=${ssams_digest%% *}
    [[ $ssams_digest =~ ^[a-f0-9]{64}$ ]] || fail 'SHA-256 값을 계산하지 못했습니다.'
    printf '%s  %s\n' "$ssams_digest" "$ssams_name.partial" | shasum -a 256 --check
    printf '%s  %s\n' "$ssams_digest" "$ssams_name" > "$ssams_name.sha256.partial"
    mv -- "$ssams_name.sha256.partial" "$ssams_name.sha256"
    mv -- "$ssams_name.partial" "$ssams_name"
)
ssams_complete=true
printf '\n백업 완료: %s/%s\n' "$ssams_run_dir" "$ssams_name"
printf 'SSH 전송 + AES256 암호화 + gzip 검사 + SHA-256 기록 완료. DB 복원 시험은 별도입니다.\n'
