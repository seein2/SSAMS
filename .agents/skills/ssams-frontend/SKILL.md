---
name: ssams-frontend
description: Grow Up의 Thymeleaf, CSS, 브라우저 JavaScript, 다국어, 모바일 화면과 사용자 흐름을 변경할 때 사용한다. 서버 내부 로직만 바꾸는 작업은 제외한다.
---

# SSAMS 화면

저장소 루트 AGENTS.md를 기준으로 역할, 대상 URL, 재현 동작, 기대 화면을 확인한다.

1. Controller의 view 이름과 Model을 해당 templates 파일에 연결한다. th:replace와 실제 로드되는 CSS·스크립트를 추적하고 templates/fragments와 기능별 fragments 중 재사용할 부분만 확인한다.
2. 관리자·코치·학부모 중 영향을 받는 화면을 구분한다. 공용 스타일은 다른 역할, 테마, 좁은 화면에서의 영향도 확인한다. 문구는 messages.properties와 messages_en.properties의 키·치환 인자를 대조한다.
3. 폼은 action, CSRF, 검증 오류 시 입력 복원, 선택한 자녀와 날짜 유지 여부를 확인한다. 공지 사진 업로드는 전용 multipart 처리와 함께 검토한다. 버튼 숨김으로 접근 제어를 대신하지 않는다.
4. 관련 MockMvc 테스트를 실행한다. 타이머·푸시·테마는 src/test/js의 해당 테스트를 먼저 실행한다. 브라우저 확인은 합성 데이터가 있는 로컬 환경에서만 수행한다.
5. 변경한 흐름을 모바일 폭과 데스크톱에서 점검하고 키보드 포커스, 빈 상태·오류·뒤로 가기 중 관련 항목을 확인한다. 실제 화면에서 확인하지 못한 부분은 명시한다.

완료 보고에서 서버 렌더링, Node 로직, 실제 브라우저 확인을 구분한다. 검증 명령은 docs/development.md를 참조한다.
