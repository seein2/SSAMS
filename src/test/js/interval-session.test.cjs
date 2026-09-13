const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {randomUUID} = require('node:crypto');

const source = readFileSync(path.join(__dirname, '../../main/resources/static/js/interval-session.js'), 'utf8');
const roster = [
    {id: '9007199254740993', name: '김민준'},
    {id: '9007199254740995', name: '이서연'},
    {id: '37', name: '박지호'}
];
const ids = roster.map(student => student.id);

function response({id = '9007199254740997', status = 200, url = `/records/interval/${id}`} = {}) {
    return {ok: status >= 200 && status < 300, status, json: async () => ({id, url})};
}

function browser({students = roster, owner = '42', memory = new Map(), localMemory = new Map(),
    clock = {time: Date.parse('2026-09-12T11:22:33.137Z'), wallShift: 0}, storageUnavailable = false,
    localStorageUnavailable = false, online = true, send = async () => response()} = {}) {
    const elements = new Map();
    const defaults = {distance: '50', stroke: '자유형', 'interval-minutes': '1', 'interval-seconds': '30', repetitions: '2'};
    const storageKey = `ssams.interval-session.v1:${owner}`;
    const requests = [];
    const windowListeners = new Map();
    const timeouts = new Map();
    let timeoutId = 0;
    let tick;
    let context;
    const element = id => {
        if (!elements.has(id)) elements.set(id, {
            value: defaults[id] || '', textContent: '', innerHTML: '', dataset: {}, options: [], disabled: false,
            hidden: id === 'live-view' || id === 'results-view', listeners: {},
            classList: {toggle() {}}, addEventListener(type, listener) {this.listeners[type] = listener;},
            setAttribute() {}, removeAttribute() {}, validationMessage: '',
            setCustomValidity(message) {this.validationMessage = message;},
            reportValidity() {
                this.reportedValidity = id === 'session-setup-form'
                    ? Array.from(elements.values()).every(value => !value.validationMessage) : !this.validationMessage;
                return this.reportedValidity;
            },
            showModal() {this.open = true;}, close() {this.open = false;},
            focus(options) {context.document.activeElement = this; this.focusOptions = options;}
        });
        return elements.get(id);
    };
    element('session-setup-form').dataset.sessionOwner = owner;
    element('session-setup-form').dataset.resultsUrl = '/records/interval';
    element('session-students').options = students.map(student => ({value: student.id, textContent: student.name}));
    element('stroke').options = [{value: defaults.stroke}];
    const markup = () => element('selected-roster').innerHTML + element('available-roster').innerHTML;
    const buttons = () => [...element('live-cards').innerHTML.matchAll(/<button\b[^>]*>/g)].map(match => match[0]);
    const button = (student, action) => {
        const tag = buttons().find(value => value.includes(`data-student="${student}"`) && value.includes(`data-action="${action}"`));
        assert.ok(tag, `${student} 학생의 ${action} 버튼이 표시되어야 함`);
        return {dataset: Object.fromEntries([...tag.matchAll(/data-([\w-]+)="([^"]*)"/g)].map(([, key, value]) => [key, value])),
            disabled: /\sdisabled(?:\s|>|=)/.test(tag)};
    };
    const origin = clock.time;
    class ClockDate extends Date {
        constructor(...args) {super(...(args.length ? args : [clock.time + clock.wallShift]));}
        static now() {return clock.time + clock.wallShift;}
    }
    context = {
        Date: ClockDate, performance: {now: () => clock.time - origin},
        setInterval(callback) {tick = callback;},
        crypto: {randomUUID}, AbortController, navigator: {onLine: online},
        setTimeout(callback, delay) {const id = ++timeoutId; timeouts.set(id, {callback, delay}); return id;},
        clearTimeout(id) {timeouts.delete(id);},
        window: {
            scrollTo() {},
            addEventListener(type, listener) {
                const listeners = windowListeners.get(type) || [];
                listeners.push(listener); windowListeners.set(type, listeners);
            }
        },
        fetch(url, options) {
            const request = {url, options, body: JSON.parse(options.body)};
            requests.push(request);
            return send(request);
        },
        localStorage: {
            get length() {if (localStorageUnavailable) throw new Error('Storage disabled'); return localMemory.size;},
            key(index) {if (localStorageUnavailable) throw new Error('Storage disabled'); return [...localMemory.keys()][index] ?? null;},
            getItem(key) {if (localStorageUnavailable) throw new Error('Storage disabled'); return localMemory.get(key) ?? null;},
            setItem(key, value) {if (localStorageUnavailable) throw new Error('Storage disabled'); localMemory.set(key, value);},
            removeItem(key) {if (localStorageUnavailable) throw new Error('Storage disabled'); localMemory.delete(key);}
        },
        sessionStorage: {
            getItem(key) {if (storageUnavailable) throw new Error('Storage disabled'); return memory.get(key) || null;},
            setItem(key, value) {if (storageUnavailable) throw new Error('Storage disabled'); memory.set(key, value);},
            removeItem(key) {if (storageUnavailable) throw new Error('Storage disabled'); memory.delete(key);}
        },
        document: {
            activeElement: null, getElementById: element,
            querySelector(selector) {
                if (selector === 'meta[name="_csrf"]') return {content: 'test-csrf-token'};
                if (selector === 'meta[name="_csrf_header"]') return {content: 'X-CSRF-TOKEN'};
                if (selector === '.session-available-scroll') return element('available-scroll');
                const checkbox = selector.match(/^\[data-student-select="(\d+)"\]$/);
                if (checkbox && markup().includes(`data-student-select="${checkbox[1]}"`)) return element(`checkbox-${checkbox[1]}`);
                return null;
            },
            querySelectorAll(selector) {
                if (selector !== '[data-elapsed]') return [];
                return [...element('live-cards').innerHTML.matchAll(/data-elapsed="(\d+)"/g)].map(([, id]) => {
                    const clockElement = element(`timer-${id}`);
                    clockElement.dataset.elapsed = id;
                    return clockElement;
                });
            }
        }
    };
    vm.runInNewContext(source, context);
    const emit = (id, type, event = {}) => element(id).listeners[type]({preventDefault() {}, ...event});
    return {
        element, memory, localMemory, clock, context, requests,
        async flush() {await new Promise(resolve => setImmediate(resolve));},
        online() {context.navigator.onLine = true; (windowListeners.get('online') || []).forEach(listener => listener({}));},
        expireRequests() {[...timeouts.values()].forEach(({callback}) => callback());},
        setStorageUnavailable(value) {storageUnavailable = value;},
        key: () => storageKey, saved: () => JSON.parse(memory.get(storageKey) || 'null'),
        pending: () => [...localMemory.entries()].filter(([key]) => key.startsWith(`ssams.interval-result.pending.v1:${owner}:`))
            .map(([key, value]) => ({key, payload: JSON.parse(value)})),
        ids: group => [...element(`${group}-roster`).innerHTML.matchAll(/data-student-select="(\d+)"/g)].map(([, id]) => id),
        click: id => emit(id, 'click'),
        select(id, checked = true) {
            emit('setup-roster', 'change', {target: {matches: () => true, dataset: {studentSelect: id}, checked}});
        },
        move(id, action) {emit('setup-roster', 'click', {target: {closest: () => ({dataset: {student: id, action}})}});},
        search(value) {element('student-search').value = value; element('student-search').focus(); emit('student-search', 'input');},
        input(id, value) {element(id).value = value; emit(id, 'input');},
        enterSearch() {
            let prevented = false;
            emit('student-search', 'keydown', {key: 'Enter', preventDefault() {prevented = true;}});
            return prevented;
        },
        prepare(repetitions = 2) {element('repetitions').value = String(repetitions); emit('session-setup-form', 'submit');},
        act(id, action) {emit('live-cards', 'click', {target: {closest: () => button(id, action)}});},
        advance(milliseconds) {clock.time += milliseconds; tick();}
    };
}

test('학생 선택·해제·재선택과 순서 이동은 Long 식별자를 그대로 유지한다', () => {
    // given: 정수 정밀도 범위를 넘는 ID를 가진 학생과 비어 있는 선택 목록
    const page = browser();
    assert.equal(page.element('prepare-session').disabled, true);
    assert.deepEqual(page.ids('available'), ids);

    // when: 역순으로 선택하고 일부 해제·재선택한 뒤 출발 순서를 이동
    page.select(ids[1]); page.select(ids[0]); page.select(ids[2]);
    page.select(ids[1], false);
    assert.deepEqual(page.ids('available'), [ids[1]]);
    page.select(ids[1]); page.move(ids[1], 'move-up'); page.move(ids[0], 'move-up');
    page.prepare();

    // then: 선택 순서와 이동 결과가 진행 세션에 반영되고 서로 다른 Long ID가 합쳐지지 않음
    assert.deepEqual(page.ids('selected'), [ids[0], ids[1], ids[2]]);
    assert.deepEqual(page.saved().session.students.map(student => student.id), [ids[0], ids[1], ids[2]]);
    assert.equal(page.element('selected-count').textContent, '3명 선택');
});

test('많은 학생의 이름 검색은 미선택 목록만 좁히고 Enter로 세션을 시작하지 않는다', () => {
    // given: 60명 중 한 명을 선택한 설정 화면
    const students = Array.from({length: 60}, (_, index) => ({id: String(index + 100), name: `학생${String(index + 1).padStart(3, '0')}`}));
    const page = browser({students});
    page.select('100');

    // when: 공백을 포함한 이름 검색 후 결과를 선택하고 일치하지 않는 이름으로 검색
    page.search('  학생060  ');
    assert.deepEqual(page.ids('available'), ['159']);
    page.select('159'); page.search('<img src=x>');
    const prevented = page.enterSearch();

    // then: 선택 학생은 계속 위에 남고 결과 없음과 검색 포커스를 유지하며 설정 화면에 머묾
    assert.deepEqual(page.ids('selected'), ['100', '159']);
    assert.deepEqual(page.ids('available'), []);
    assert.equal(page.element('available-empty').hidden, false);
    assert.equal(page.context.document.activeElement, page.element('student-search'));
    assert.equal(prevented, true);
    assert.equal(page.saved(), null);
    assert.doesNotMatch(page.element('available-roster').innerHTML, /<img/);
});

test('참여할 학생이 없으면 진행 세션을 생성하지 않는다', () => {
    // given: 등록된 학생이 없는 설정 화면
    const page = browser({students: []});

    // when: 학생 없이 세션 시작 시도
    page.prepare();

    // then: 학생이 없다는 안내와 비활성 시작 버튼을 표시하고 설정 화면을 유지
    assert.equal(page.saved(), null);
    assert.equal(page.element('prepare-session').disabled, true);
    assert.match(page.element('available-empty').textContent, /학생이 없습니다/);
    assert.equal(page.element('live-view').hidden, true);
});

test('목표 인터벌이 0초이면 입력 오류를 표시하고 진행 세션을 생성하지 않는다', () => {
    // given: 학생을 선택했지만 인터벌이 0초인 설정 화면
    const page = browser();
    page.select(ids[0]);
    page.element('interval-minutes').value = '0'; page.element('interval-seconds').value = '0';

    // when: 잘못된 설정으로 세션 시작 시도
    page.prepare();

    // then: 1초 이상 입력하도록 안내하고 기록이나 타이머를 만들지 않음
    assert.equal(page.saved(), null);
    assert.equal(page.element('live-view').hidden, true);
    assert.equal(page.element('session-setup-form').reportedValidity, false);
    assert.match(page.element('interval-seconds').validationMessage, /1초 이상/);
});

for (const id of ['interval-minutes', 'interval-seconds']) {
    test(`0초 인터벌 오류 후 ${id} 입력을 수정하면 다시 시작할 수 있다`, () => {
        // given: 0초 인터벌로 제출해 입력 오류가 표시된 설정 화면
        const page = browser();
        page.select(ids[0]);
        page.element('interval-minutes').value = '0'; page.element('interval-seconds').value = '0';
        page.prepare();

        // when: 분 또는 초를 1로 수정하고 세션 시작
        page.input(id, '1');
        assert.equal(page.element('interval-seconds').validationMessage, '');
        page.prepare();

        // then: 이전 입력 오류가 해제되고 수정한 인터벌로 세션을 생성
        assert.equal(page.element('session-setup-form').reportedValidity, true);
        assert.equal(page.element('live-view').hidden, false);
        assert.equal(page.saved().session.config.interval, id === 'interval-minutes' ? 60000 : 1000);
    });
}

test('학생별 출발 버튼을 누른 시점부터 독립적으로 측정하고 목표 인터벌이 지나도 자동 출발하지 않는다', () => {
    // given: 두 학생이 대기 중인 진행 화면
    const page = browser();
    page.select(ids[0]); page.select(ids[1]); page.prepare();

    // when: 목표 인터벌을 넘겨 기다린 뒤 10초 간격으로 출발시키고 5초 더 경과
    page.advance(180000);
    assert.equal(page.element(`timer-${ids[0]}`).textContent, '00:00.0');
    page.act(ids[0], 'start'); page.advance(10000); page.act(ids[1], 'start'); page.advance(5000);

    // then: 각 학생의 출발 시점에 따른 15초·5초가 표시되고 다음 회차는 대기 상태
    assert.equal(page.element(`timer-${ids[0]}`).textContent, '00:15.0');
    assert.equal(page.element(`timer-${ids[1]}`).textContent, '00:05.0');
    assert.ok(page.saved().session.students.every(student => student.records[1].status === 'pending'));
});

test('도착 기록 직후 반복 입력은 다음 회차를 시작하지 않고 이후 출발은 새로 측정한다', () => {
    // given: 한 학생이 첫 회차를 측정 중인 진행 화면
    const page = browser();
    page.select(ids[0]); page.prepare(); page.act(ids[0], 'start');

    // when: 42.5초 뒤 도착을 기록하고 즉시 출발한 뒤 충분한 간격 후 다시 출발
    page.advance(42500); page.act(ids[0], 'arrive'); page.act(ids[0], 'start');
    assert.equal(page.saved().session.students[0].records[1].status, 'pending');
    page.advance(500); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');

    // then: 첫 기록을 보존하고 두 번째 기록이 10초로 종료되며 최종 결과를 표시
    const records = page.saved().session.students[0].records;
    assert.deepEqual(records.map(record => record.finish - record.start), [42500, 10000]);
    assert.equal(page.saved().view, 'results');
    assert.equal(page.element('results-view').hidden, false);
    assert.match(page.element('results-table').innerHTML, /00:42\.5/);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
});

test('백그라운드에서 타이머 갱신이 중단되어도 실제 경과 시간을 반영한다', () => {
    // given: 출발한 학생의 타이머
    const page = browser();
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start');

    // when: 갱신 콜백 실행 없이 10초 경과한 뒤 화면을 갱신하고 도착 기록
    page.clock.time += 10000;
    page.advance(0); page.act(ids[0], 'arrive');

    // then: 콜백 호출 횟수 대신 출발·도착 차이로 10초를 기록
    const record = page.saved().session.students[0].records[0];
    assert.equal(record.finish - record.start, 10000);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
});

test('미출발과 미완주 처리는 회차를 종료하고 완주 시간으로 집계하지 않는다', () => {
    // given: 한 학생의 두 회차 세션
    const page = browser();
    page.select(ids[0]); page.prepare();

    // when: 첫 회차는 미출발, 두 번째 회차는 출발 후 미완주로 처리
    page.act(ids[0], 'dns'); page.advance(500); page.act(ids[0], 'start');
    page.advance(10000); page.act(ids[0], 'dnf');

    // then: 각 상태를 보존하고 모든 회차 종료 시 결과 화면을 표시
    assert.deepEqual(page.saved().session.students[0].records.map(record => record.status), ['dns', 'dnf']);
    assert.equal(page.saved().view, 'results');
    assert.match(page.element('results-table').innerHTML, /미출발/);
    assert.match(page.element('results-table').innerHTML, /미완주/);
    assert.doesNotMatch(page.element('results-table').innerHTML, /00:10\.0/);
});

test('조기 종료 취소는 진행을 유지하고 종료 확정은 완주 기록을 보존하며 나머지 상태를 확정한다', () => {
    // given: 완주 기록·수영 중·출발 대기 회차가 함께 있는 세션
    const page = browser();
    ids.forEach(id => page.select(id)); page.prepare();
    page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    page.act(ids[1], 'start');

    // when: 종료 대화상자를 취소한 뒤 다시 열어 확정
    page.click('finish-session'); page.click('cancel-finish');
    assert.equal(page.saved().view, 'live');
    page.click('finish-session'); page.click('confirm-finish');

    // then: 기존 완주 시간은 유지하고 수영 중은 미완주, 대기는 미출발로 결과에 표시
    const students = page.saved().session.students;
    assert.equal(students[0].records[0].finish - students[0].records[0].start, 10000);
    assert.equal(students[1].records[0].status, 'dnf');
    assert.equal(students[2].records[0].status, 'dns');
    assert.ok(students.every(student => student.records[1].status === 'dns'));
    assert.equal(page.saved().view, 'results');
});

test('새로고침은 학생 순서와 진행 중인 출발 시점을 복원한다', () => {
    // given: 출발 순서를 바꾸고 한 학생이 10초 동안 수영 중인 세션
    const page = browser();
    page.select(ids[1]); page.select(ids[0]); page.prepare(); page.act(ids[1], 'start'); page.advance(10000);
    const saved = page.saved();

    // when: 동일한 계정과 탭 저장소로 화면을 다시 열기
    const restored = browser({memory: page.memory, clock: page.clock});

    // then: 선택 순서·회차 상태·실제 출발을 보존하고 경과 시간을 이어서 표시
    assert.deepEqual(restored.saved(), saved);
    assert.deepEqual(restored.ids('selected'), [ids[1], ids[0]]);
    assert.equal(restored.element(`timer-${ids[1]}`).textContent, '00:10.0');
    restored.advance(5000);
    assert.equal(restored.element(`timer-${ids[1]}`).textContent, '00:15.0');
});

test('결과 복원 후 새 세션 취소는 결과를 유지하고 새 세션 확정은 이전 기록을 제거한다', () => {
    // given: 마지막 회차를 완주한 뒤 다시 연 결과 화면
    const page = browser();
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    const restored = browser({memory: page.memory, clock: page.clock});

    // when: 새 세션 생성을 취소한 다음 다시 열어 확정
    restored.click('new-session'); restored.click('cancel-new-session');
    assert.equal(restored.saved().view, 'results');
    assert.match(restored.element('results-table').innerHTML, /00:10\.0/);
    restored.click('new-session'); restored.click('confirm-new-session');

    // then: 이전 임시 기록을 지우고 설정 화면에서 새 측정을 준비
    assert.equal(restored.saved(), null);
    assert.equal(restored.element('setup-view').hidden, false);
    assert.equal(restored.element('results-view').hidden, true);
});

test('다른 계정으로 화면을 열면 이전 계정의 임시 기록을 복원하거나 덮어쓰지 않는다', () => {
    // given: 첫 번째 계정의 수영 중인 임시 기록
    const first = browser({owner: '42'});
    first.select(ids[0]); first.prepare(); first.act(ids[0], 'start');
    const original = first.memory.get(first.key());

    // when: 같은 탭 저장소에서 두 번째 계정으로 별도 세션을 시작
    const second = browser({owner: '43', memory: first.memory, clock: first.clock});
    assert.equal(second.saved(), null);
    second.select(ids[1]); second.prepare();

    // then: 계정별 저장 키를 사용하며 앞 계정의 기록을 그대로 보존
    assert.notEqual(first.key(), second.key());
    assert.equal(first.memory.get(first.key()), original);
    assert.deepEqual(second.saved().session.students.map(student => student.id), [ids[1]]);
});

test('현재 학생 명단에 없는 학생의 저장 기록은 복원하지 않는다', () => {
    // given: 현재 명단에서 제외된 학생을 포함한 이전 세션
    const page = browser();
    page.select(ids[0]); page.prepare();

    // when: 해당 학생을 제외한 명단으로 화면을 다시 열기
    const restored = browser({memory: page.memory, students: roster.slice(1)});

    // then: 사라진 학생의 이름이나 타이머를 잘못 연결하지 않고 설정 화면을 표시
    assert.equal(restored.element('setup-view').hidden, false);
    assert.equal(restored.element('live-view').hidden, true);
    assert.equal(restored.saved(), null);
});

for (const [name, corrupt] of [
    ['중복 학생 ID', value => value.session.students.push({...value.session.students[0]})],
    ['비문자열 학생 ID', value => value.session.students[0].id = Number(value.session.students[0].id)],
    ['동시에 측정 중인 두 회차', value => value.session.students[0].records[1] = {...value.session.students[0].records[0]}],
    ['도착이 출발보다 이른 기록', value => Object.assign(value.session.students[0].records[0], {status: 'complete', finish: 1})],
    ['대기 뒤에 완주가 있는 순서', value => {
        const record = value.session.students[0].records[0];
        value.session.students[0].records[1] = {status: 'complete', start: record.start, finish: record.start + 1000};
        value.session.students[0].records[0] = {status: 'pending', start: null, finish: null};
    }],
    ['진행 중 회차를 포함한 결과 화면', value => value.view = 'results'],
    ['종료된 세션의 진행 화면', value => value.session.students[0].records.forEach(record => Object.assign(record, {status: 'dns', start: null, finish: null}))]
]) {
    test(`임시 세션에 ${name} 오류가 있으면 폐기하고 새 설정을 표시한다`, () => {
        // given: 측정 중인 정상 세션에서 한 가지 상태만 변조한 임시 기록
        const page = browser();
        page.select(ids[0]); page.prepare(); page.act(ids[0], 'start');
        const saved = page.saved(); corrupt(saved); page.memory.set(page.key(), JSON.stringify(saved));

        // when: 오염된 임시 세션으로 페이지를 다시 열기
        const restored = browser({memory: page.memory, clock: page.clock});

        // then: 부정확한 타이머와 결과를 복원하지 않고 임시 기록을 제거
        assert.equal(restored.element('setup-view').hidden, false);
        assert.equal(restored.element('live-view').hidden, true);
        assert.equal(restored.saved(), null);
    });
}

test('브라우저 임시 저장소가 차단되어도 타이머와 최종 결과를 사용할 수 있다', () => {
    // given: sessionStorage 읽기·쓰기가 모두 차단된 브라우저
    const page = browser({storageUnavailable: true});
    page.select(ids[0]); page.prepare(1);

    // when: 학생을 출발시키고 10초 뒤 도착 기록
    page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');

    // then: 임시 저장 없이도 측정을 중단하지 않고 최종 결과를 표시
    assert.equal(page.element('results-view').hidden, false);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
    assert.equal(page.saved(), null);
});

test('브라우저 임시 저장이 다시 가능해지면 다음 기록부터 결과를 보관한다', () => {
    // given: 임시 저장이 차단된 상태에서 진행 중인 세션
    const page = browser({storageUnavailable: true});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start');

    // when: 브라우저 저장이 다시 가능해진 뒤 도착 기록
    page.setStorageUnavailable(false);
    page.advance(10000); page.act(ids[0], 'arrive');

    // then: 측정 결과를 실제로 임시 보관하고 결과 화면에 표시
    assert.equal(page.saved().view, 'results');
    const record = page.saved().session.students[0].records[0];
    assert.equal(record.status, 'complete');
    assert.equal(record.finish - record.start, 10000);
    assert.equal(page.element('results-view').hidden, false);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
});

test('학생 이름의 HTML 특수문자는 선택 목록과 타이머·결과에서 텍스트로 표시한다', () => {
    // given: 마크업처럼 보이는 문자가 들어 있는 학생 이름
    const page = browser({students: [{id: '37', name: '<img src=x onerror="alert(1)">&민준'}]});

    // when: 해당 학생을 선택하고 미출발로 세션을 종료
    page.select('37'); page.prepare(1); page.act('37', 'dns');

    // then: 어느 화면에서도 이름을 실행 가능한 HTML 태그로 삽입하지 않음
    for (const id of ['selected-roster', 'live-cards', 'results-table']) {
        assert.doesNotMatch(page.element(id).innerHTML, /<img\b/);
        assert.match(page.element(id).innerHTML, /&lt;img/);
    }
});

test('모든 학생의 회차가 끝난 경우에만 결과를 서버에 저장하고 Long ID를 보존한다', async () => {
    // given: 두 학생이 참여하는 한 회차 세션
    const page = browser();
    page.select(ids[1]); page.select(ids[0]); page.prepare(1);

    // when: 한 학생만 완주한 뒤 나머지 학생도 완주
    page.act(ids[1], 'start'); page.advance(12500); page.act(ids[1], 'arrive');
    await page.flush();
    assert.equal(page.requests.length, 0);
    page.act(ids[0], 'start'); page.advance(15000); page.act(ids[0], 'arrive');
    await page.flush();

    // then: 완성된 결과를 한 번만 전송하고 학생 순서·기록·보안 설정과 조회 링크를 유지
    assert.equal(page.requests.length, 1);
    const {url, options, body} = page.requests[0];
    assert.equal(url, '/records/interval');
    assert.equal(options.method, 'POST');
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.redirect, 'error');
    assert.equal(options.cache, 'no-store');
    assert.equal(options.headers['Content-Type'], 'application/json');
    assert.equal(options.headers['X-CSRF-TOKEN'], 'test-csrf-token');
    assert.match(body.clientSessionId, /^[0-9a-f]{8}-[0-9a-f-]{27}$/i);
    assert.equal(body.completedAt, page.clock.time);
    assert.deepEqual(body.config, {distance: 50, stroke: '자유형', interval: 90000, repetitions: 1});
    assert.deepEqual(body.students.map(student => student.id), [ids[1], ids[0]]);
    assert.deepEqual(body.students.map(student => student.records[0].finish - student.records[0].start), [12500, 15000]);
    assert.equal(page.element('saved-result-link').href, '/records/interval/9007199254740997');
    assert.equal(page.element('saved-result-link').hidden, false);
    assert.equal(page.pending().length, 0);
});

test('조기 종료를 취소하면 저장하지 않고 확정하면 완주·미완주·미출발을 함께 보관한다', async () => {
    // given: 완주한 학생과 수영 중인 학생이 있는 두 회차 세션
    const page = browser();
    page.select(ids[0]); page.select(ids[1]); page.prepare();
    page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    page.act(ids[1], 'start');

    // when: 조기 종료를 취소한 다음 다시 열어 확정
    page.click('finish-session'); page.click('cancel-finish');
    await page.flush();
    assert.equal(page.requests.length, 0);
    page.click('finish-session'); page.click('confirm-finish');
    await page.flush();

    // then: 각 학생의 확정된 상태와 기존 완주 시간을 하나의 결과로 저장
    assert.equal(page.requests.length, 1);
    const students = page.requests[0].body.students;
    assert.deepEqual(students.map(student => student.records.map(record => record.status)), [['complete', 'dns'], ['dnf', 'dns']]);
    assert.equal(students[0].records[0].finish - students[0].records[0].start, 10000);
});

test('저장 실패 후 다시 저장하면 완료 시각과 세션 식별자를 포함한 같은 결과를 재전송한다', async () => {
    // given: 첫 저장 요청에 연결 오류가 발생하는 완주 세션
    let attempts = 0;
    const page = browser({send: async () => {if (++attempts === 1) throw new TypeError('Network unavailable'); return response();}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    await page.flush();
    const original = page.requests[0].options.body;
    assert.equal(page.pending().length, 1);

    // when: 시간이 지난 뒤 결과 저장을 다시 요청
    page.advance(60000); page.click('save-result');
    await page.flush();

    // then: 새 결과를 만들지 않고 같은 내용을 재시도하며 성공한 대기 항목만 제거
    assert.equal(page.requests.length, 2);
    assert.equal(page.requests[1].options.body, original);
    assert.equal(page.pending().length, 0);
    assert.equal(page.element('saved-result-link').hidden, false);
});

test('서버 저장 직후 응답이 끊겨도 새로고침 재시도는 같은 세션 식별자를 사용한다', async () => {
    // given: 결과를 수신했지만 응답 전달에 실패하는 서버
    const received = new Map();
    let loseResponse = true;
    const send = async request => {
        received.set(request.body.clientSessionId, request.options.body);
        if (loseResponse) throw new TypeError('Response lost');
        return response();
    };
    const page = browser({send});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();
    const original = page.requests[0].body;

    // when: 연결 복구 후 같은 탭에서 결과 화면을 다시 열기
    loseResponse = false;
    const restored = browser({send, memory: page.memory, localMemory: page.localMemory, clock: page.clock});
    await restored.flush();

    // then: 서버에는 논리적 결과가 하나만 남고 재조회 링크가 표시
    assert.equal(received.size, 1);
    assert.ok(restored.requests.length >= 1);
    assert.ok(restored.requests.every(request => request.body.clientSessionId === original.clientSessionId));
    assert.equal(restored.element('saved-result-link').hidden, false);
    assert.equal(restored.pending().length, 0);
});

test('오프라인 완료 결과는 새 세션을 시작해도 남고 명단이 바뀐 다음 접속에서 전송된다', async () => {
    // given: 인터넷 연결 없이 종료한 한 학생의 결과
    const page = browser({online: false, send: async () => {throw new TypeError('Offline');}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    await page.flush();
    assert.equal(page.pending().length, 1);

    // when: 새 세션으로 이동한 후 해당 학생이 없는 명단과 연결된 상태로 다시 접속
    page.click('new-session'); page.click('confirm-new-session');
    assert.equal(page.saved(), null);
    assert.equal(page.pending().length, 1);
    const restored = browser({localMemory: page.localMemory, students: roster.slice(1), clock: page.clock});
    await restored.flush();

    // then: 현재 명단과 별개인 이전 결과를 원래 학생 식별자로 보관하고 대기 목록에서 제거
    assert.equal(restored.requests.length, 1);
    assert.equal(restored.requests[0].body.students[0].id, ids[0]);
    assert.equal(restored.requests[0].body.students[0].records[0].finish - restored.requests[0].body.students[0].records[0].start, 10000);
    assert.equal(restored.pending().length, 0);
    assert.equal(restored.element('setup-view').hidden, false);
});

test('다른 계정으로 접속하면 이전 계정의 대기 결과를 전송하거나 지우지 않는다', async () => {
    // given: 첫 계정에서 연결 오류로 저장을 기다리는 결과
    const first = browser({owner: '42', online: false, send: async () => {throw new TypeError('Offline');}});
    first.select(ids[0]); first.prepare(1); first.act(ids[0], 'dns');
    await first.flush();
    const original = [...first.localMemory.entries()];

    // when: 같은 기기에서 다른 계정으로 접속하고 연결 복구 이벤트 발생
    const second = browser({owner: '43', localMemory: first.localMemory});
    second.online();
    await second.flush();

    // then: 다른 계정의 결과는 전송 대상이 아니며 저장 내용을 그대로 유지
    assert.equal(second.requests.length, 0);
    assert.deepEqual([...first.localMemory.entries()], original);
    assert.equal(second.pending().length, 0);
});

test('같은 계정의 두 탭이 종료한 서로 다른 세션은 대기 저장소에서 덮어쓰지 않는다', async () => {
    // given: 같은 계정과 영구 저장소를 공유하는 오프라인 두 탭
    const localMemory = new Map();
    const offline = {localMemory, online: false, send: async () => {throw new TypeError('Offline');}};
    const first = browser(offline);
    const second = browser(offline);

    // when: 두 탭에서 각기 다른 학생의 세션을 종료
    first.select(ids[0]); first.prepare(1); first.act(ids[0], 'dns');
    second.select(ids[1]); second.prepare(1); second.act(ids[1], 'dns');
    await first.flush(); await second.flush();

    // then: 각각의 식별자로 두 결과를 보존하며 어느 한 결과도 덮어쓰지 않음
    const pending = first.pending();
    assert.equal(pending.length, 2);
    assert.notEqual(pending[0].payload.clientSessionId, pending[1].payload.clientSessionId);
    assert.deepEqual(pending.map(item => item.payload.students[0].id).sort(), [ids[0], ids[1]].sort());
});

test('이전 결과의 늦은 응답이 새 세션의 결과를 저장 완료로 표시하지 않는다', async () => {
    // given: 서버 응답이 대기 중인 첫 세션의 결과
    const replies = [];
    const page = browser({send: () => new Promise(resolve => replies.push(resolve))});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();
    const firstId = page.requests[0].body.clientSessionId;

    // when: 두 번째 세션을 종료한 뒤 첫 번째 세션의 응답만 도착
    page.click('new-session'); page.click('confirm-new-session');
    page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();
    replies[0](response({id: '51'}));
    await page.flush();

    // then: 현재 결과는 저장 대기를 유지하고 첫 번째 결과의 조회 링크를 표시하지 않음
    assert.notEqual(page.saved().session.clientSessionId, firstId);
    assert.equal(page.element('saved-result-link').hidden, true);
    assert.equal(page.pending().length, 1);
    assert.equal(page.pending()[0].payload.clientSessionId, page.saved().session.clientSessionId);
});

test('서버와 대기 저장소가 모두 실패하면 결과를 지우는 새 세션 확정을 차단한다', async () => {
    // given: 브라우저 저장소와 네트워크가 모두 차단된 완주 세션
    const page = browser({storageUnavailable: true, localStorageUnavailable: true,
        send: async () => {throw new TypeError('Offline');}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    await page.flush();

    // when: 결과 저장 전에 새 세션을 생성하려고 시도
    page.click('new-session'); page.click('confirm-new-session');

    // then: 측정한 결과를 화면에 유지하며 저장 실패로 새 세션 확정이 비활성화됨
    assert.equal(page.element('confirm-new-session').disabled, true);
    assert.equal(page.element('results-view').hidden, false);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
});

test('브라우저 대기 저장소가 차단되어도 서버 저장 성공 후에는 새 세션을 시작할 수 있다', async () => {
    // given: 브라우저의 두 저장소가 차단된 상태에서 서버 저장에 성공한 결과
    const page = browser({storageUnavailable: true, localStorageUnavailable: true});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();

    // when: 결과를 확인한 뒤 새 세션 생성을 확정
    page.click('new-session'); page.click('confirm-new-session');

    // then: 서버에 저장된 결과의 손실 없이 새 설정 화면을 표시
    assert.equal(page.requests.length, 1);
    assert.equal(page.element('setup-view').hidden, false);
    assert.equal(page.element('results-view').hidden, true);
});

test('진행 중 새로고침 후 종료해도 준비할 때 정한 세션 식별자를 사용한다', async () => {
    // given: 준비된 세션에서 한 학생이 수영 중인 상태
    const page = browser();
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(5000);
    const originalId = page.saved().session.clientSessionId;

    // when: 같은 탭을 복원한 후 추가 5초가 지나 도착
    const restored = browser({memory: page.memory, localMemory: page.localMemory, clock: page.clock});
    restored.advance(5000); restored.act(ids[0], 'arrive');
    await restored.flush();

    // then: 원래 세션 식별자로 하나의 10초 기록을 저장
    assert.equal(restored.requests.length, 1);
    assert.equal(restored.requests[0].body.clientSessionId, originalId);
    const record = restored.requests[0].body.students[0].records[0];
    assert.equal(record.finish - record.start, 10000);
});

test('서버가 인증 오류를 반환하면 저장 완료로 표시하거나 대기 결과를 삭제하지 않는다', async () => {
    // given: 세션 인증이 만료되어 서버가 저장을 거절하는 상태
    const page = browser({send: async () => response({status: 403})});
    page.select(ids[0]); page.prepare(1);

    // when: 모든 회차를 미출발로 종료하고 저장 응답을 기다림
    page.act(ids[0], 'dns');
    await page.flush();

    // then: 재시도할 수 있도록 결과를 보존하고 잘못된 조회 링크를 표시하지 않음
    assert.equal(page.pending().length, 1);
    assert.equal(page.element('saved-result-link').hidden, true);
    assert.equal(page.element('save-result').hidden, false);
    assert.equal(page.element('save-result').disabled, false);
});

test('저장 요청이 응답하지 않으면 제한 시간에 중단하고 결과를 재시도 대상으로 보존한다', async () => {
    // given: 응답을 완료하지 않는 저장 요청
    const page = browser({send: request => new Promise((resolve, reject) => {
        request.options.signal.addEventListener('abort', () => reject(new Error('Aborted')));
    })});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();

    // when: 저장 요청의 제한 시간 경과
    page.expireRequests();
    await page.flush();

    // then: 요청은 중단되고 입력 버튼을 다시 사용해 같은 결과를 재전송할 수 있음
    assert.equal(page.requests[0].options.signal.aborted, true);
    assert.equal(page.pending().length, 1);
    assert.equal(page.element('save-result').hidden, false);
    assert.equal(page.element('save-result').disabled, false);
});

test('연결 복구 시 대기 결과를 자동으로 재시도하고 완료된 결과는 새로고침해도 다시 저장하지 않는다', async () => {
    // given: 첫 저장 요청이 실패해 대기 중인 결과
    let connected = false;
    const page = browser({send: async () => {if (!connected) throw new TypeError('Offline'); return response();}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    await page.flush();

    // when: 온라인 상태로 전환한 다음 저장 완료 화면을 다시 열기
    connected = true; page.online();
    await page.flush();
    const restored = browser({memory: page.memory, localMemory: page.localMemory, clock: page.clock});
    await restored.flush();

    // then: 원래 결과의 재시도만 전송하고 완료된 결과의 링크를 추가 저장 없이 복원
    assert.equal(page.requests.length, 2);
    assert.equal(page.requests[1].options.body, page.requests[0].options.body);
    assert.equal(restored.requests.length, 0);
    assert.equal(restored.element('saved-result-link').hidden, false);
    assert.equal(restored.element('saved-result-link').href, '/records/interval/9007199254740997');
});

test('두 세션 중 한 건의 저장이 실패해도 성공한 건만 대기 목록에서 제거한다', async () => {
    // given: 같은 계정에서 저장을 기다리는 서로 다른 두 세션
    const localMemory = new Map();
    const offline = {localMemory, send: async () => {throw new TypeError('Offline');}};
    const first = browser(offline);
    first.select(ids[0]); first.prepare(1); first.act(ids[0], 'dns');
    await first.flush();
    const second = browser(offline);
    second.select(ids[1]); second.prepare(1); second.act(ids[1], 'dns');
    await second.flush();

    // when: 첫 학생의 결과만 저장할 수 있는 상태에서 대기 목록 재시도
    const retry = browser({localMemory, send: async request => {
        if (request.body.students[0].id === ids[1]) throw new TypeError('Temporary failure');
        return response();
    }});
    await retry.flush();

    // then: 두 결과를 개별 처리하고 실패한 두 번째 결과만 재시도할 수 있게 유지
    assert.equal(retry.requests.length, 2);
    assert.equal(retry.pending().length, 1);
    assert.equal(retry.pending()[0].payload.students[0].id, ids[1]);
    assert.equal(retry.element('pending-results').hidden, false);
});

test('결과 저장을 반복 입력해도 응답을 기다리는 같은 세션의 요청을 중복 전송하지 않는다', async () => {
    // given: 서버 응답이 아직 도착하지 않은 저장 요청
    let reply;
    const page = browser({send: () => new Promise(resolve => {reply = resolve;})});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');

    // when: 저장 버튼과 연결 복구 이벤트가 연속으로 발생한 뒤 응답 도착
    page.click('save-result'); page.online(); page.click('retry-pending-results');
    await page.flush();
    assert.equal(page.requests.length, 1);
    reply(response());
    await page.flush();

    // then: 결과는 한 요청으로 저장되고 재조회 링크가 표시됨
    assert.equal(page.requests.length, 1);
    assert.equal(page.pending().length, 0);
    assert.equal(page.element('saved-result-link').hidden, false);
});

test('저장 응답에 다른 사이트 URL이 있어도 검증된 결과 ID로 서비스 내부 조회 링크를 만든다', async () => {
    // given: 정상 식별자와 서비스 외부 주소를 함께 반환하는 저장 응답
    const page = browser({send: async () => response({url: 'https://untrusted.example/results'})});
    page.select(ids[0]); page.prepare(1);

    // when: 세션을 종료하고 저장 응답을 수신
    page.act(ids[0], 'dns');
    await page.flush();

    // then: 결과 버튼은 서버 응답 URL 대신 현재 서비스의 결과 상세 경로를 가리킴
    assert.equal(page.element('saved-result-link').href, '/records/interval/9007199254740997');
});

test('대기 저장소가 차단된 완료 결과도 학생 명단이 바뀐 새로고침에서 복원해 저장한다', async () => {
    // given: localStorage와 서버 저장이 실패해 sessionStorage에만 남은 완주 결과
    const page = browser({localStorageUnavailable: true, send: async () => {throw new TypeError('Offline');}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    await page.flush();
    const clientSessionId = page.saved().session.clientSessionId;
    assert.equal(page.pending().length, 0);

    // when: 해당 학생이 활성 명단에서 빠진 뒤 같은 탭을 다시 열고 서버 저장 응답 수신
    const restored = browser({memory: page.memory, localStorageUnavailable: true,
        students: roster.slice(1), clock: page.clock});
    await restored.flush();

    // then: 완료 결과와 당시 학생 이름을 유지하며 원래 식별자로 저장하고 새 선택 목록에는 포함하지 않음
    assert.equal(restored.element('results-view').hidden, false);
    assert.match(restored.element('results-table').innerHTML, /김민준/);
    assert.match(restored.element('results-table').innerHTML, /00:10\.0/);
    assert.deepEqual(restored.ids('selected'), []);
    assert.equal(restored.requests.length, 1);
    assert.equal(restored.requests[0].body.clientSessionId, clientSessionId);
    assert.equal(restored.requests[0].body.students[0].id, ids[0]);
    assert.equal(Object.hasOwn(restored.requests[0].body.students[0], 'name'), false);
    assert.equal(restored.element('saved-result-link').hidden, false);
});

test('학생 이름과 세션 식별자가 없던 이전 완료 기록도 현재 명단과 별개로 복원해 저장한다', async () => {
    // given: 구버전 형식으로 남아 있는 완료 기록과 현재 명단에서 제외된 학생
    const page = browser({localStorageUnavailable: true, send: async () => {throw new TypeError('Offline');}});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start'); page.advance(10000); page.act(ids[0], 'arrive');
    await page.flush();
    const legacy = page.saved();
    delete legacy.session.clientSessionId;
    delete legacy.session.completedAt;
    delete legacy.session.students[0].name;
    page.memory.set(page.key(), JSON.stringify(legacy));

    // when: 현재 활성 명단으로 구버전 완료 기록을 복원하고 서버 저장 요청
    const restored = browser({memory: page.memory, localStorageUnavailable: true,
        students: roster.slice(1), clock: page.clock});
    await restored.flush();

    // then: 이름 확인 안내와 기존 경과 시간을 표시하고 새 식별자를 부여해 원래 학생의 결과를 저장
    assert.equal(restored.element('results-view').hidden, false);
    assert.match(restored.element('results-table').innerHTML, /학생 이름 확인 필요/);
    assert.match(restored.element('results-table').innerHTML, /00:10\.0/);
    assert.equal(restored.requests.length, 1);
    assert.match(restored.requests[0].body.clientSessionId, /^[0-9a-f]{8}-[0-9a-f-]{27}$/i);
    assert.equal(restored.requests[0].body.students[0].id, ids[0]);
    assert.equal(restored.element('saved-result-link').hidden, false);
});

test('새 세션 대화상자를 연 상태에서 서버 저장이 완료되면 확정 버튼과 안내를 갱신한다', async () => {
    // given: localStorage가 차단되고 저장 응답 대기 중에 열린 새 세션 대화상자
    let reply;
    const page = browser({localStorageUnavailable: true, send: () => new Promise(resolve => {reply = resolve;})});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
    page.click('new-session');
    assert.equal(page.element('confirm-new-session').disabled, true);

    // when: 대화상자를 닫지 않은 상태에서 서버의 저장 성공 응답 도착
    reply(response());
    await page.flush();

    // then: 저장된 결과를 안내하고 즉시 새 세션으로 이동할 수 있도록 확정 버튼을 활성화
    assert.equal(page.element('new-session-dialog').open, true);
    assert.equal(page.element('confirm-new-session').disabled, false);
    assert.match(page.element('new-session-description').textContent, /저장한 결과/);
    page.click('confirm-new-session');
    assert.equal(page.element('setup-view').hidden, false);
    assert.equal(page.element('new-session-dialog').open, false);
});

for (const source of [undefined, '/records/interval/session/results']) {
    test(`이전 저장 경로 ${source ?? '미지정'}의 결과 ID는 재사용하지 않고 통합 인터벌로 다시 저장한다`, async () => {
        // given: 이전 결과 테이블의 ID가 남아 있는 완료 스냅샷
        const page = browser();
        page.select(ids[0]); page.prepare(1); page.act(ids[0], 'dns');
        await page.flush();
        const saved = page.saved();
        saved.session.resultSource = source;
        saved.session.resultId = '123';
        page.memory.set('ssams.interval-session.v1:42', JSON.stringify(saved));

        // when: 통합된 인터벌 화면에서 기존 완료 결과를 복원
        const restored = browser({memory: page.memory, localMemory: page.localMemory, clock: page.clock,
            send: async () => response({id: '456'})});
        await restored.flush();

        // then: 원본 세션 ID와 기록으로 새 저장 경로에 재요청하고 새 결과 링크만 표시
        assert.equal(restored.requests.length, 1);
        assert.equal(restored.requests[0].url, '/records/interval');
        assert.equal(restored.requests[0].body.clientSessionId, saved.session.clientSessionId);
        assert.deepEqual(restored.requests[0].body.students, page.requests[0].body.students);
        assert.equal(restored.element('saved-result-link').href, '/records/interval/456');
        assert.equal(restored.saved().session.resultSource, '/records/interval');
    });
}
