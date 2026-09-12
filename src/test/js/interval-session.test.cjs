const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = readFileSync(path.join(__dirname, '../../main/resources/static/js/interval-session.js'), 'utf8');
const roster = [
    {id: '9007199254740993', name: '김민준'},
    {id: '9007199254740995', name: '이서연'},
    {id: '37', name: '박지호'}
];
const ids = roster.map(student => student.id);

function browser({students = roster, owner = '42', memory = new Map(),
    clock = {time: Date.parse('2026-09-12T11:22:33.137Z'), wallShift: 0}, stroke = '자유형', storageUnavailable = false} = {}) {
    const elements = new Map();
    const defaults = {distance: '50', stroke, 'interval-minutes': '1', 'interval-seconds': '30', repetitions: '2'};
    const reads = [];
    const downloads = [];
    let tick;
    let context;
    const element = id => {
        if (!elements.has(id)) elements.set(id, {
            value: defaults[id] || '', textContent: '', innerHTML: '', dataset: {}, options: [],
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
    element('session-students').options = students.map(student => ({value: student.id, textContent: student.name}));
    element('stroke').options = [{value: stroke}];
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
        Date: ClockDate, performance: {timeOrigin: origin, now: () => clock.time - origin}, Blob,
        setInterval(callback) {tick = callback;}, clearTimeout() {}, setTimeout() {},
        window: {scrollTo() {}},
        fetch() {assert.fail('인터벌 진행은 서버 저장 요청을 보내면 안 됨');},
        URL: {createObjectURL(blob) {downloads.push({blob}); return 'blob:interval-test';}, revokeObjectURL() {}},
        sessionStorage: {
            getItem(key) {reads.push(key); if (storageUnavailable) throw new Error('Storage disabled'); return memory.get(key) || null;},
            setItem(key, value) {if (storageUnavailable) throw new Error('Storage disabled'); memory.set(key, value);},
            removeItem(key) {if (storageUnavailable) throw new Error('Storage disabled'); memory.delete(key);}
        },
        document: {
            activeElement: null, getElementById: element,
            body: {append() {}},
            createElement() {
                const anchor = {click() {this.clicked = true;}, remove() {this.removed = true;}};
                downloads.at(-1).anchor = anchor;
                return anchor;
            },
            querySelector(selector) {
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
        element, memory, clock, downloads, context,
        setStorageUnavailable(value) {storageUnavailable = value;},
        key: () => reads[0], saved: () => JSON.parse(memory.get(reads[0]) || 'null'),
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

function parseCsv(csv) {
    const rows = [];
    let row = [], field = '', quoted = false;
    for (let index = 0; index < csv.length; index++) {
        const character = csv[index];
        if (character === '"') {
            if (quoted && csv[index + 1] === '"') {field += '"'; index++;}
            else quoted = !quoted;
        } else if (character === ',' && !quoted) {row.push(field); field = '';}
        else if (character === '\r' && csv[index + 1] === '\n' && !quoted) {
            row.push(field); rows.push(row); row = []; field = ''; index++;
        } else field += character;
    }
    assert.equal(quoted, false);
    row.push(field); rows.push(row);
    return rows;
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

    // then: 저장 실패가 측정을 중단하지 않고 결과와 임시 보관 불가 안내를 표시
    assert.equal(page.element('results-view').hidden, false);
    assert.match(page.element('results-table').innerHTML, /00:10\.0/);
    assert.equal(page.element('session-storage-label').textContent, '임시 보관 불가');
    assert.match(page.element('session-storage-description').textContent, /새로고침하면 기록이 사라집니다/);
    assert.equal(page.element('results-storage-label').textContent, '임시 보관 불가');
});

test('브라우저 임시 저장이 다시 가능해지면 다음 기록부터 보관 안내를 복구한다', () => {
    // given: 임시 저장이 차단된 상태에서 진행 중인 세션
    const page = browser({storageUnavailable: true});
    page.select(ids[0]); page.prepare(1); page.act(ids[0], 'start');

    // when: 브라우저 저장이 다시 가능해진 뒤 도착 기록
    page.setStorageUnavailable(false);
    page.advance(10000); page.act(ids[0], 'arrive');

    // then: 최종 결과를 실제로 임시 보관하고 현재 저장 상태에 맞는 안내를 표시
    assert.equal(page.saved().view, 'results');
    assert.equal(page.element('session-storage-label').textContent, '탭에 임시 보관');
    assert.match(page.element('session-storage-description').textContent, /인터넷에 연결된 상태에서 이 탭을 새로고침하면 이어서 진행/);
    assert.equal(page.element('results-storage-label').textContent, '탭에 임시 보관');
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

test('CSV는 회차별 경과 시간과 상태를 내보내고 쉼표·따옴표·개행과 수식 시작 문자를 안전하게 처리한다', async () => {
    // given: CSV 수식과 특수문자를 포함한 학생 이름·영법 및 완주·미출발 결과
    const students = [{id: '37', name: '=SUM(1,2)\n"학생"'}, {id: '38', name: '\t홍길동'}, {id: '39', name: '  +홍길동'}];
    const stroke = '자유형,"특별"\n두 번째 줄';
    const page = browser({students, stroke});
    students.forEach(student => page.select(student.id)); page.prepare(1);
    page.act('37', 'start'); page.advance(42500); page.act('37', 'arrive');
    page.act('38', 'dns'); page.act('39', 'dns');

    // when: 결과 CSV 다운로드
    page.click('export-results');
    const download = page.downloads[0];
    const bytes = Buffer.from(await download.blob.arrayBuffer());
    const rows = parseCsv(bytes.subarray(3).toString('utf8'));
    const column = name => rows[0].indexOf(name);

    // then: CSV 구조와 기록은 보존하면서 수식이 실행되지 않도록 이름을 텍스트로 내보냄
    assert.deepEqual([...bytes.subarray(0, 3)], [0xef, 0xbb, 0xbf]);
    assert.equal(download.anchor.clicked, true);
    assert.equal(download.anchor.removed, true);
    assert.equal(rows.length, 4);
    assert.ok(rows.every(row => row.length === rows[0].length));
    assert.ok(rows.slice(1).every(row => row[column('영법')] === stroke));
    assert.equal(rows[1][column('학생')], "'" + students[0].name);
    assert.equal(rows[2][column('학생')], "'" + students[1].name);
    assert.equal(rows[3][column('학생')], "'" + students[2].name);
    assert.equal(rows[1][column('상태')], '완주');
    assert.equal(rows[1][column('경과 시간(ms)')], '42500');
    assert.equal(rows[2][column('상태')], '미출발');
    assert.equal(rows[2][column('경과 시간(ms)')], '');
    assert.ok(!rows[0].some(header => /실제 출발|실제 도착/.test(header)));
});
