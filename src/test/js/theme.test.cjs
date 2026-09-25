const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const script = readFileSync(path.join(__dirname, '../../main/resources/static/js/theme.js'), 'utf8');

function browser({stored = null, dark = false, blocked = false, noSettings = false} = {}) {
    const documentEvents = {}, windowEvents = {};
    const root = {dataset: {}};
    const meta = {content: '#2563eb'};
    const status = {dataset: {saved: 'saved', unsaved: 'unsaved'}};
    const choices = noSettings ? [] : ['light', 'dark'].map(value => ({value, disabled: true, checked: false, matches: () => true}));
    let mediaChange;
    const media = {matches: dark, addEventListener: (_, listener) => { mediaChange = listener; }};
    const storage = {
        getItem: () => { if (blocked) throw new Error('blocked'); return stored; },
        setItem: (_, value) => { if (blocked) throw new Error('blocked'); stored = value; }
    };
    vm.runInNewContext(script, {
        document: {documentElement: root,
            querySelector: selector => selector.startsWith('meta') ? meta : (noSettings ? null : status),
            querySelectorAll: () => choices,
            addEventListener: (name, listener) => { documentEvents[name] = listener; }},
        window: {localStorage: storage, matchMedia: () => media,
            addEventListener: (name, listener) => { windowEvents[name] = listener; }}
    });
    return {root, meta, choices, status, saved: () => stored,
        ready: () => documentEvents.DOMContentLoaded(),
        change: value => { const input = choices.find(choice => choice.value === value); input.checked = true; documentEvents.change({target: input}); },
        clickSelected: () => documentEvents.click({target: choices.find(choice => choice.checked)}),
        system: dark => { media.matches = dark; mediaChange?.(); },
        otherTab: value => { stored = value; windowEvents.storage({key: 'ssams.theme'}); },
        restore: value => { stored = value; windowEvents.pageshow({persisted: true}); }
    };
}

test('저장된 모드는 본문 로드 전 적용되고 기기 설정보다 우선한다', () => {
    // given: 기기는 라이트이고 저장된 선택은 다크
    const page = browser({stored: 'dark'});
    // when: 본문이 준비됨
    page.ready();
    // then: 다크 테마와 브라우저 색상 및 선택 UI가 일치
    assert.equal(page.root.dataset.theme, 'dark');
    assert.equal(page.meta.content, '#0b121c');
    assert.equal(page.choices[1].checked, true);
    assert.equal(page.choices[1].disabled, false);
});

test('기기가 다크여도 처음에는 라이트이고 라이트를 다시 누르면 선택을 저장한다', () => {
    // given: 기기가 다크이지만 저장된 선택은 없는 화면
    const page = browser({dark: true});
    // when: 기본으로 선택된 라이트를 다시 누른 뒤 기기가 라이트로 바뀜
    page.clickSelected();
    page.system(false);
    // then: 명시적으로 저장한 라이트모드를 유지
    assert.equal(page.saved(), 'light');
    assert.equal(page.root.dataset.theme, 'light');
});

test('선택 이력이 없는 방문자는 기기 모드가 바뀌어도 라이트를 유지한다', () => {
    // given: 저장 이력이 없는 라이트 기기
    const page = browser();
    // when: 기기가 다크모드로 전환됨
    page.system(true);
    // then: 기본 라이트를 유지하고 명시적 선택값은 저장하지 않음
    assert.equal(page.root.dataset.theme, 'light');
    assert.equal(page.saved(), null);
});

test('직접 선택한 모드는 다음 페이지에서도 유지되고 이후 기기 변경을 무시한다', () => {
    // given: 저장 이력이 없는 방문자
    const page = browser();
    // when: 다크를 선택한 후 기기 모드가 변경되고 다른 페이지가 열림
    page.change('dark');
    page.system(true);
    const next = browser({stored: page.saved(), dark: false, noSettings: true});
    // then: 두 페이지 모두 다크이고 저장 완료를 알림
    assert.equal(page.root.dataset.theme, 'dark');
    assert.equal(next.root.dataset.theme, 'dark');
    assert.equal(page.status.textContent, 'saved');
});

test('저장소가 차단돼도 현재 화면 전환은 가능하고 저장 실패를 알린다', () => {
    // given: 브라우저 저장소 접근이 차단된 방문자
    const page = browser({blocked: true});
    // when: 다크모드 선택
    page.change('dark');
    // then: 화면은 다크로 전환하고 저장했다고 표시하지 않음
    assert.equal(page.root.dataset.theme, 'dark');
    assert.equal(page.saved(), null);
    assert.equal(page.status.textContent, 'unsaved');
});

test('유효하지 않은 저장값은 기기 설정과 관계없이 라이트로 대체한다', () => {
    // given: 유효하지 않은 저장값과 다크 기기
    const page = browser({stored: 'invalid', dark: true});
    // when: 설정 UI가 준비됨
    page.ready();
    // then: 임의의 값 대신 기본 라이트를 적용
    assert.equal(page.root.dataset.theme, 'light');
    assert.equal(page.choices[0].checked, true);
});

test('다른 탭의 변경은 현재 화면과 선택 UI에 동기화한다', () => {
    // given: 현재 탭에 라이트 선택
    const page = browser({stored: 'light'});
    // when: 다른 탭에서 다크 선택
    page.otherTab('dark');
    // then: 현재 화면과 라디오가 다크로 일치
    assert.equal(page.root.dataset.theme, 'dark');
    assert.equal(page.choices[1].checked, true);
    assert.equal(page.choices[0].checked, false);
});

test('뒤로 가기로 복원된 화면에도 최신 브라우저 선택을 적용한다', () => {
    // given: 다크였던 페이지를 떠난 뒤 라이트를 선택한 상태
    const page = browser({stored: 'dark'});
    // when: 이전 페이지가 브라우저 캐시에서 복원됨
    page.restore('light');
    // then: 복원 전 모드가 아닌 최신 선택으로 표시
    assert.equal(page.root.dataset.theme, 'light');
    assert.equal(page.meta.content, '#2563eb');
});
