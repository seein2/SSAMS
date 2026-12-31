---
name: ssams-git
description: SSAMS 기능·수정 요청을 구현하기 전 브랜치를 준비하고, 검토 대기나 수정 요청, 커밋·Push·PR·develop 병합과 병합 후 정리를 처리한다. 단순 질문이나 읽기 전용 리뷰에는 브랜치를 만들지 않는다.
---

# SSAMS Git 작업

저장소 루트 AGENTS.md §7이 승인과 커밋의 기준이다. 현재 요청이 시작, 수정, 검토, 승인 후 처리 중 어디에 해당하는지 먼저 판단한다. 스킬 호출 자체는 승인 근거가 될 수 없다.

## 시작과 이어서 작업하기

1. `git status --short --branch -uall`, `git worktree list`로 브랜치·인덱스·미추적 파일을 확인한다. origin의 조회·푸시 대상이 모두 GitHub의 `seein2/SSAMS`인지 확인하되 인증 정보를 출력하지 않는다.
2. 같은 작업이면 기존 브랜치와 작업 내용을 유지한다. 새 작업에 미커밋 변경이나 진행 중인 Git 작업이 있으면 보존하고 중단한다. 임의로 stash, reset, clean하지 않는다.
3. 새 작업은 `git fetch origin develop` 후 로컬·원격에 없는 짧은 이름을 고른다. `git switch --no-track -c "$branch" origin/develop` 후 HEAD가 원격 develop과 같은지 확인한다. 로컬 develop의 독립 커밋은 덮어쓰지 않는다.

## 검토 대기

- 관련 검증과 전체 빌드 후 `git log --oneline origin/develop..HEAD`, `git diff origin/develop...HEAD`, `git diff HEAD`, `git status --short -uall`을 확인한다. 새 파일은 별도로 읽고 비밀값·로컬 기록·무관한 변경이 없는지 점검한다.
- 현재 브랜치, 기준 develop SHA, HEAD, 기존 커밋과 미커밋 파일, 검증 결과와 미확인 사항을 보고한다. 비교용으로 `git diff --no-ext-diff --binary HEAD | git hash-object --stdin` 값과 각 미추적 파일의 경로·모드·`git hash-object -- <파일>` 값을 작업 대화에 남긴다. 파이프 오류도 확인한다.
- 여기서 멈춘다. 승인 후 같은 정보를 다시 비교한다. 검토 근거가 사라졌거나 내용이 달라지면 다시 검증·보고한다. 수정 요청과 병합 지시가 함께 오면 수정본부터 다시 검토받는다.

## 승인된 단계만 실행

1. origin의 develop과 작업 브랜치 최신 상태를 조회한다. 기준 브랜치 이동, 알 수 없는 커밋, 다른 PR이나 작업자와의 충돌이 있으면 중단한다. 기존 검토된 커밋은 유지하고 남은 변경만 경로별로 `git add -- <파일>` 한다. 매 단위마다 `git diff --cached --check`와 `git diff --cached`로 범위를 대조한 뒤 커밋한다.
2. 작업 트리가 깨끗하고 전체 커밋과 diff가 승인 범위와 일치하면 HEAD SHA를 기록한다. `git push -u origin "HEAD:refs/heads/$branch"`로 해당 브랜치만 보낸다. 이미 같은 SHA가 올라가 있다면 재전송하지 않는다.
3. GitHub에서 같은 저장소의 head 작업 브랜치와 base develop이 일치하는 열린 PR을 찾아 재사용하거나 없으면 생성한다. 한국어 제목·본문에 목적, 변경 요약, 실행한 검증과 남은 위험을 적고 PR 링크를 알린다. 원문 로그·개인정보는 제외한다.
4. [develop PR 검증](../../../docs/development.md#develop-pr-검증)에 따라 해당 PR의 최신 승인 HEAD에 연결된 `ci.yml`의 `pull_request` 실행을 확인한다. GitHub Actions의 최신 실행과 `SSAMS Verify` Job이 모두 `completed` 및 `success`여야 한다. PR 번호·head SHA·base를 대조하고 임시 병합 커밋과 작업 HEAD를 혼동하지 않는다. 이전 실행의 성공, 빈 상태 목록, 동일 이름의 외부 검사, 생략·취소·시간 초과는 통과 근거로 쓰지 않는다.
5. 대기·실행 중이면 실행 링크를 공유하고 간격을 두어 상태를 확인한다. 30분이 지나도 미완료이거나 실행을 식별할 수 없으면 병합·정리를 보류하고 상태를 보고한다. 실패 시 최초 오류와 위치를 확인하고 코드 변경이 필요하면 검토 단계로 돌아간다.
6. 병합 직전에 최신 CI 성공과 검토 범위가 그대로인지, 초안이 아니며 충돌 없이 병합 가능하고 모든 필수 검사·리뷰가 충족됐는지 다시 확인한다. 대상 저장소·base·head와 SHA를 다시 대조하고 GitHub 병합 도구에 `merge_method=merge`, `expected_head_sha=<승인된 HEAD>`를 지정한다. 실패나 응답 유실 시 PR 상태부터 재조회한다.

## 병합 확인과 정리

- GitHub에서 해당 PR의 병합 완료와 merge SHA를 확인한다. `git fetch origin develop` 후 `git merge-base --is-ancestor`로 작업 HEAD가 merge SHA에, merge SHA가 origin/develop에 포함됐는지 각각 확인한다.
- 작업 트리가 깨끗하고 로컬 develop이 origin/develop과 같거나 그 조상일 때만 `git switch develop`, `git merge --ff-only origin/develop`을 실행한다. 다른 worktree에서 사용 중이거나 분기했으면 중단한다.
- 삭제 대상은 이번 PR의 정확한 `codex/` 작업 브랜치 하나다. 로컬과 원격 모두 승인한 HEAD 그대로인지 확인한다. 원격이 이미 자동 삭제됐으면 건너뛰고, 남아 있으면 `git push origin --delete "$branch"`로 삭제한다. 조회 실패와 부재를 구분한다. 원격 삭제 확인 후 `git branch -d -- "$branch"`로 로컬을 정리한다.
- PR 링크, merge SHA, develop 동기화, 양쪽 브랜치 부재와 최종 작업 트리를 확인해 보고한다. 부분 실패 시 완료된 단계는 반복하지 않고 남은 단계만 실제 상태를 확인한 뒤 재개한다.
