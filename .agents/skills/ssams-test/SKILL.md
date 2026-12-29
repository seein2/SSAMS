---
name: ssams-test
description: SSAMS의 회귀 시나리오 설계, JUnit·MockMvc·Testcontainers·Node 테스트 작성, 검증 범위 선택 및 실패 원인 분석에 사용한다.
---

# SSAMS 검증

공통 테스트 작성 규칙과 완료 기준은 저장소 루트 AGENTS.md, 실행 명령은 docs/development.md를 따른다. 변경 경로와 재현 조건 또는 실패한 테스트 이름에서 시작한다.

1. 같은 기능의 테스트 이름·조건·기대 결과를 검색한다. 버그는 수정 전 실패를 재현하고, 기존 사례가 보호하지 않는 동작을 하나씩 추가한다. 신규·수정 테스트 본문의 단계별 주석을 확인한다.
2. 순수 규칙은 JUnit, HTTP 권한·모델·거부 응답은 MockMvc, 실제 SQL·잠금·커밋은 MySQL Testcontainers를 선택한다. 실제 쿠키 전송은 SessionCookieHttpIntegrationTest, 중복 저장은 IntervalRecordServiceIntegrationTest를 필요할 때만 참고한다. 커밋 이후 처리를 검증할 때 테스트 트랜잭션의 자동 롤백에 주의한다.
3. 필터 실행 전 정확한 클래스·메서드 이름을 확인한다. JS는 해당 .test.cjs부터, 백업은 합성 데이터용 test-backup.sh만 실행한다. 운영 DB·실제 사진·외부 전송을 사용하지 않는다.
4. 실패하면 build/test-results/test의 해당 XML에서 첫 원인과 위치를 확인한다. Spring의 failure threshold는 연쇄 실패일 수 있다. Docker, 테스트 경로, 클래스패스, 신규 회귀를 구분한다. 사진 경로는 저장소 밖이어야 한다. 로그 전체나 비밀값을 복사하지 않는다.
5. 수정 후 실패한 검사부터 다시 실행하고 최종 빌드에서 누락·실패·건너뜀·UP-TO-DATE를 구분한다. 필터 실행이나 이전 XML만으로 전체 통과를 보고하지 않는다.

완료 시 검증한 동작, 실패 원인과 해결 여부, 미검증 범위를 요약한다.
