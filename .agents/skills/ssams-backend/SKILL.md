---
name: ssams-backend
description: SSAMS의 Spring MVC 요청 처리, 업무 규칙, JPA 조회·저장, 트랜잭션과 DB 변경 영향 분석에 사용한다. 화면 스타일만 바꾸는 작업은 제외한다.
---

# SSAMS 백엔드

공통 기준은 저장소 루트 AGENTS.md를 따른다. 요청에서 행위자, 대상 데이터, 변경 전후 동작을 찾아 해당 기능의 진입점과 인접 테스트부터 읽는다. 직접 구현을 원하는 개발자에게는 요청한 단계까지 설명한다.

1. URL이면 auth/config/SecurityConfig.java와 Controller에서 출발한다. 역할 검사 후 Service·조회 조건에서 계정 상태와 소유권을 어디서 확인하는지 추적한다. 공지 이미지의 permitAll은 NoticeImageService.read와 거부 응답까지 함께 확인한다.
2. 변경되는 값이 Form → Service → 저장소를 거쳐 어디서 검증되는지 확인한다. 기존 Projection, 서비스 호출, 조회 조건으로 충분한지 먼저 본다.
3. 쓰기라면 실제 트랜잭션 진입점, 잠금 순서, flush·커밋·롤백 시점을 추적한다. 학부모 연결은 ChildRegistrationService, 재전송은 IntervalRecordService.save, 공지 후속 처리는 NoticeImageService와 NoticePushService가 관련될 때만 참조한다. 잠금이나 커밋 이후 처리를 편의상 이동하지 않는다.
4. DB 영향이 있으면 해당 Flyway 이력과 Entity 매핑, 기존 행 보존·제약·복구 계획을 대조한다. 적용된 이력을 덮어쓰지 않는다. 스키마와 데이터 변경은 영향 분석 후 별도 승인 범위를 확인한다.
5. 관련 서비스·웹 테스트와 계층 검사를 실행한다. DB 변경은 DatabaseSchemaMigrationTest에서 신규 설치와 해당 이전 버전의 업그레이드를 확인한다. 동시성 변경은 요청 순서와 실제 저장 결과를 설명한다.

완료 전 접근 거부, 실패 시 보존되는 데이터, 실제 실행한 검증을 확인한다. 명령은 docs/development.md의 검증 절을 사용한다.
