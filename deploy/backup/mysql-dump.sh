#!/usr/bin/env bash
# ssams-backup.sh가 SSH 표준 입력으로 전달하는 읽기 전용 서버 도우미.
set -euo pipefail

fail() { printf '서버 백업 오류: %s\n' "$*" >&2; exit 1; }

[[ $# -eq 6 ]] || fail '백업 인자가 올바르지 않습니다.'
ssams_mode=$1
ssams_env_file=$2
ssams_compose_file=$3
ssams_service=$4
ssams_expected_db=$5
ssams_project=$6
[[ $ssams_mode == check || $ssams_mode == dump ]] || fail '지원하지 않는 실행 모드입니다.'
[[ $ssams_expected_db =~ ^[a-zA-Z0-9_]+$ ]] || fail 'DB 이름을 확인하세요.'
[[ $ssams_service =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]*$ ]] || fail 'MySQL 서비스 이름을 확인하세요.'
[[ $ssams_project =~ ^[a-z0-9][a-z0-9_-]*$ ]] || fail 'Compose 프로젝트 이름을 확인하세요.'
[[ $ssams_env_file == /* && $ssams_compose_file == /* ]] || fail '서버 설정 경로는 절대 경로여야 합니다.'
[[ -r $ssams_env_file && -r $ssams_compose_file ]] || fail '서버의 env 파일 또는 Compose 파일을 읽을 수 없습니다.'

# SSH에는 TTY를 배정하지 않으므로 sudo 암호를 묻거나 출력 스트림에 섞지 않는다.
ssams_compose=(sudo -n docker compose --project-name "$ssams_project"
    --env-file "$ssams_env_file" -f "$ssams_compose_file" exec -T "$ssams_service")

# DB 암호는 컨테이너 안에서만 참조한다. Mac으로 전달하거나 인자로 출력하지 않는다.
# stdin을 닫아 Docker가 SSH로 전달 중인 이 스크립트의 나머지를 소비하지 않게 한다.
ssams_check=$("${ssams_compose[@]}" sh -c '
    : "${MYSQL_DATABASE:?}" "${MYSQL_USER:?}" "${MYSQL_PASSWORD:?}"
    MYSQL_PWD="$MYSQL_PASSWORD" exec mysql \
        --protocol=TCP --host=127.0.0.1 --connect-timeout=10 \
        --user="$MYSQL_USER" --database="$MYSQL_DATABASE" \
        --batch --skip-column-names --execute="
        SELECT DATABASE(), COUNT(*), COALESCE(SUM(ENGINE <> '\''InnoDB'\''), 0),
          (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = DATABASE()),
          (SELECT COUNT(*) FROM information_schema.EVENTS WHERE EVENT_SCHEMA = DATABASE())
        FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = '\''BASE TABLE'\'';"
' < /dev/null) || fail 'DB 사전 검사에 실패했습니다. SSH 사용자에게 비대화형 sudo 사용 권한이 있는지와 MySQL 상태를 확인하세요.'

IFS=$'\t' read -r ssams_actual_db ssams_tables ssams_other_engines ssams_routines ssams_events <<< "$ssams_check"
[[ $ssams_actual_db == "$ssams_expected_db" ]] || fail '설정한 DB 이름과 실제 연결된 DB 이름이 다릅니다.'
[[ $ssams_tables =~ ^[0-9]+$ && $ssams_tables -gt 0 ]] || fail '백업할 기본 테이블이 없습니다.'
[[ $ssams_other_engines == 0 ]] || fail 'InnoDB가 아닌 테이블이 있어 일관된 백업을 보장할 수 없습니다.'
[[ $ssams_routines == 0 && $ssams_events == 0 ]] || fail '루틴 또는 DB 이벤트가 발견됐습니다. 백업 범위를 먼저 재검토하세요.'

if [[ $ssams_mode == check ]]; then
    printf 'DB 사전 검사 통과: %s, InnoDB 테이블 %s개\n' "$ssams_actual_db" "$ssams_tables"
    exit 0
fi

# 이 파이프라인의 pipefail은 바깥 bash에서 적용된다. dump 실패를 gzip 성공으로 숨기지 않는다.
"${ssams_compose[@]}" sh -c '
    MYSQL_PWD="$MYSQL_PASSWORD" exec mysqldump \
        --protocol=TCP --host=127.0.0.1 --user="$MYSQL_USER" \
        --single-transaction --quick --no-tablespaces --set-gtid-purged=OFF \
        --hex-blob --default-character-set=utf8mb4 "$MYSQL_DATABASE"
' < /dev/null | gzip -c
