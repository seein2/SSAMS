(() => {
    const $ = id => document.getElementById(id);
    const form = $('session-setup-form');
    if (!form) return;

    const students = new Map(Array.from($('session-students').options)
        .filter(option => /^[1-9]\d*$/.test(option.value))
        .map((option, index) => [option.value, {name: option.textContent, color: index % 6}]));
    const strokes = new Set(Array.from($('stroke').options, option => option.value));
    const storageKey = `ssams.interval-session.v1:${form.dataset.sessionOwner}`;
    const labels = {complete: '완주', dnf: '미완주', dns: '미출발'};
    const escape = value => String(value).replace(/[&<>"']/g, character => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[character]));
    const now = () => Date.now();
    const number = id => Number($(id).value);
    const timer = milliseconds => {
        if (!Number.isFinite(milliseconds)) return '—';
        const tenths = Math.floor(Math.max(0, milliseconds) / 100);
        return `${String(Math.floor(tenths / 600)).padStart(2, '0')}:${String(Math.floor(tenths / 10) % 60).padStart(2, '0')}.${tenths % 10}`;
    };
    let selected = [];
    let session = null;
    let view = 'setup';
    let storageFailed = false;
    let messageTimeout;
    const lastAction = new Map();

    const notify = message => {
        clearTimeout(messageTimeout);
        $('session-message').textContent = message + (storageFailed ? ' 이 브라우저에서 임시 보관이 불가능합니다. 새로고침 전 CSV를 내려받으세요.' : '');
        $('session-message').hidden = false;
        if (!storageFailed) messageTimeout = setTimeout(() => { $('session-message').hidden = true; }, 5000);
    };
    const config = () => ({distance: number('distance'), stroke: $('stroke').value,
        interval: (number('interval-minutes') * 60 + number('interval-seconds')) * 1000,
        repetitions: number('repetitions')});
    const validConfig = value => value && [25, 50, 100, 200].includes(value.distance)
        && strokes.has(value.stroke)
        && Number.isInteger(value.interval) && value.interval % 1000 === 0 && value.interval >= 1000 && value.interval <= 3599000
        && Number.isInteger(value.repetitions) && value.repetitions >= 1 && value.repetitions <= 20;
    const current = student => student.records.findIndex(record => record.status === 'pending' || record.status === 'swimming');
    const records = () => session.students.flatMap(student => student.records);
    const started = () => session && records().some(record => record.start !== null || labels[record.status]);
    const persist = () => {
        try {
            if (session) sessionStorage.setItem(storageKey, JSON.stringify({version: 1, session, view}));
            else sessionStorage.removeItem(storageKey);
            storageFailed = false;
        } catch {
            storageFailed = true;
        }
    };
    const setView = next => {
        const stageChanged = $(`${next}-view`).hidden;
        view = next;
        ['setup', 'live', 'results'].forEach(step => {
            $(`${step}-view`).hidden = step !== view;
            const button = document.querySelector(`[data-step="${step}"]`);
            if (!button) return;
            button.disabled = step !== view;
            button.classList.toggle('is-active', step === view);
            button.classList.toggle('is-done', (step === 'setup' && view !== 'setup') || (step === 'live' && view === 'results'));
            if (step === view) button.setAttribute('aria-current', 'step');
            else button.removeAttribute('aria-current');
        });
        $('session-heading').textContent = {setup: '인터벌 설정', live: '인터벌 진행', results: '세션 결과'}[view];
        $('session-subtitle').textContent = view === 'setup'
            ? '수업에 맞는 인터벌을 설정하고, 학생의 출발 순서를 정해 주세요.'
            : `${session.config.distance}m ${session.config.stroke} · ${timer(session.config.interval)} 인터벌 · ${session.config.repetitions}회`;
        if (stageChanged) {
            window.scrollTo({top: 0, behavior: 'instant'});
            $('session-heading').setAttribute('tabindex', '-1');
            $('session-heading').focus({preventScroll: true});
        }
        return stageChanged;
    };
    const roster = () => {
        $('selected-count').textContent = `${selected.length}명 선택`;
        $('selected-roster').innerHTML = selected.map((id, index) => `<div class="session-roster-row is-selected">
                <label class="session-student-select"><input type="checkbox" data-student-select="${id}" checked>
                <span class="session-avatar" data-color="${students.get(id).color}">${escape(students.get(id).name.slice(-2))}</span><span>${escape(students.get(id).name)}<small>${index + 1}번째 출발</small></span></label>
                <div class="session-order-controls"><span class="session-order-number">${String(index + 1).padStart(2, '0')}</span>
                <button type="button" data-action="move-up" data-student="${id}" aria-label="${escape(students.get(id).name)} 출발 순서 위로" ${index <= 0 ? 'disabled' : ''}>↑</button>
                <button type="button" data-action="move-down" data-student="${id}" aria-label="${escape(students.get(id).name)} 출발 순서 아래로" ${index === selected.length - 1 ? 'disabled' : ''}>↓</button></div></div>`).join('');
        const query = $('student-search').value.normalize().trim().toLowerCase();
        const available = Array.from(students.keys()).filter(id => !selected.includes(id)
            && students.get(id).name.normalize().toLowerCase().includes(query));
        $('available-roster').innerHTML = available.map(id => `<div class="session-roster-row">
                <label class="session-student-select"><input type="checkbox" data-student-select="${id}">
                <span class="session-avatar" data-color="${students.get(id).color}">${escape(students.get(id).name.slice(-2))}</span><span>${escape(students.get(id).name)}</span></label></div>`).join('');
        $('available-count').textContent = `${available.length}명`;
        $('selected-empty').hidden = selected.length > 0;
        $('available-empty').hidden = available.length > 0;
        $('available-empty').textContent = students.size === 0 ? '참여할 학생이 없습니다.'
            : selected.length === students.size ? '모든 학생을 선택했어요.' : '검색 결과가 없어요. 다른 이름으로 찾아보세요.';
        $('prepare-session').disabled = selected.length === 0;
    };
    const recordCell = record => {
        if (!labels[record.status]) return `<span class="session-record-empty ${record.status === 'swimming' ? 'is-swimming' : ''}">${record.status === 'swimming' ? '측정 중' : '—'}</span>`;
        return `<span class="session-record-cell is-${record.status}"><strong>${record.status === 'complete' ? timer(record.finish - record.start) : labels[record.status]}</strong></span>`;
    };
    const table = () => `<table class="session-record-table"><caption class="sr-only">학생별 회차 경과 시간과 완주 상태</caption>
        <thead><tr><th scope="col">학생</th>${Array.from({length: session.config.repetitions}, (_, index) => `<th scope="col">${index + 1}회차</th>`).join('')}<th scope="col">평균 기록</th></tr></thead>
        <tbody>${session.students.map(student => {
            const completed = student.records.filter(record => record.status === 'complete');
            const average = completed.length ? timer(completed.reduce((sum, record) => sum + record.finish - record.start, 0) / completed.length) : '—';
            return `<tr><th scope="row">${escape(students.get(student.id).name)}</th>${student.records.map(record => `<td>${recordCell(record)}</td>`).join('')}<td class="session-average">${average}</td></tr>`;
        }).join('')}</tbody></table>`;
    const tick = () => {
        if (view !== 'live' || !session) return;
        const timestamp = now();
        document.querySelectorAll('[data-elapsed]').forEach(element => {
            const student = session.students.find(item => item.id === element.dataset.elapsed);
            if (!student) return;
            const round = current(student);
            element.textContent = round >= 0 && student.records[round].status === 'swimming' ? timer(timestamp - student.records[round].start) : round < 0 ? 'FINISH' : '00:00.0';
        });
    };
    const renderSession = () => {
        const active = document.activeElement;
        const focused = active?.dataset.action ? {action: active.dataset.action, student: active.dataset.student} : null;
        const value = session.config;
        const stageChanged = setView(view);
        $('live-cards').innerHTML = session.students.map((student, index) => {
            const profile = students.get(student.id);
            const name = escape(profile.name);
            const round = current(student);
            const swimming = round >= 0 && student.records[round].status === 'swimming';
            const done = round < 0;
            const latest = student.records.slice().reverse().find(record => record.status === 'complete');
            return `<article class="session-student-card ${done ? 'is-complete' : swimming ? 'is-swimming' : 'is-waiting'}">
                <div class="session-card-heading"><span class="session-avatar" data-color="${profile.color}">${escape(profile.name.slice(-2))}</span><div><h3>${name}</h3><small>${String(index + 1).padStart(2, '0')}번째 출발</small></div><span class="session-state-badge">${done ? '완료' : swimming ? '수영 중' : '출발 대기'}</span></div>
                <p class="session-current-label">${done ? `${value.repetitions}회차 종료` : `${round + 1}회차`} <span>/ ${value.repetitions}회</span></p><div class="session-clock" data-elapsed="${student.id}" aria-label="${name} 현재 회차 경과 시간">00:00.0</div>
                <div class="session-card-actions">
                ${done ? '<button type="button" class="session-main-action is-finished" disabled>기록 완료 ✓</button>' : `<button type="button" class="session-main-action ${swimming ? 'is-arrive' : 'is-start'}" data-action="${swimming ? 'arrive' : 'start'}" data-student="${student.id}" aria-label="${name} ${round + 1}회차 ${swimming ? '도착' : '출발'}">${swimming ? '도착' : '출발'}<span>${swimming ? '기록하기' : '타이머 시작'}</span></button><button type="button" class="session-skip-action" data-action="${swimming ? 'dnf' : 'dns'}" data-student="${student.id}" aria-label="${name} ${round + 1}회차 ${swimming ? '미완주' : '미출발'} 처리">${swimming ? '미완주 처리' : '이번 회차 미출발'}</button>`}
                </div><p class="session-card-last">직전 완주 기록 <strong>${latest ? timer(latest.finish - latest.start) : '—'}</strong></p></article>`;
        }).join('');
        $('live-records').innerHTML = table();
        $('back-to-setup').disabled = Boolean(started());
        if (view === 'results') $('results-table').innerHTML = table();
        tick();
        if (focused && !stageChanged) {
            const candidates = Array.from(document.querySelectorAll(`#${view}-view button[data-action]`));
            const sameStudent = button => button.dataset.student === focused.student;
            const replacement = candidates.find(button => sameStudent(button) && button.dataset.action === focused.action)
                || candidates.find(button => sameStudent(button) && ['start', 'arrive'].includes(button.dataset.action));
            replacement?.focus({preventScroll: true});
        }
    };
    const mutate = (change, message) => {
        change();
        if (records().every(record => labels[record.status])) view = 'results';
        persist();
        renderSession();
        notify(message + (view === 'results' ? ' 모든 회차가 종료되었습니다. 결과는 이 탭에 임시 보관됩니다.' : ''));
    };
    const createSession = () => {
        const value = config();
        session = {config: value, students: selected.map(id => ({id,
            records: Array.from({length: value.repetitions}, () => ({status: 'pending', start: null, finish: null}))}))};
        lastAction.clear();
        view = 'live';
    };

    $('setup-roster').addEventListener('change', event => {
        if (!event.target.matches('[data-student-select]')) return;
        const id = event.target.dataset.studentSelect;
        if (view !== 'setup' || !students.has(id)) return;
        selected = event.target.checked ? selected.includes(id) ? selected : [...selected, id] : selected.filter(value => value !== id);
        roster();
        (document.querySelector(`[data-student-select="${id}"]`) || $('student-search')).focus({preventScroll: true});
    });
    $('setup-roster').addEventListener('click', event => {
        const button = event.target.closest('button[data-action]');
        if (!button || view !== 'setup' || !['move-up', 'move-down'].includes(button.dataset.action)) return;
        const id = button.dataset.student;
        const first = selected.indexOf(id);
        const second = first + (button.dataset.action === 'move-up' ? -1 : 1);
        if (first < 0 || second < 0 || second >= selected.length) return;
        [selected[first], selected[second]] = [selected[second], selected[first]];
        roster();
        (document.querySelector(`[data-action="${button.dataset.action}"][data-student="${id}"]:not(:disabled)`)
            || document.querySelector(`[data-student-select="${id}"]`))?.focus({preventScroll: true});
    });
    $('student-search').addEventListener('input', () => {
        roster();
        document.querySelector('.session-available-scroll').scrollTop = 0;
    });
    $('student-search').addEventListener('keydown', event => {
        if (event.key === 'Enter') event.preventDefault();
    });
    form.addEventListener('submit', event => {
        event.preventDefault();
        if (view !== 'setup' || !form.reportValidity() || !selected.length) return;
        if (!validConfig(config())) return notify('설정을 확인해 주세요. 인터벌은 1초~59분 59초, 반복은 1~20회까지 가능합니다.');
        createSession();
        persist();
        renderSession();
        notify('준비되었습니다. 학생별 출발 버튼을 누르면 해당 학생의 측정이 시작됩니다.');
    });
    const handleRecordAction = event => {
        const button = event.target.closest('button[data-action]');
        if (!button || !session) return;
        const student = session.students.find(item => item.id === button.dataset.student);
        if (!student) return;
        const action = button.dataset.action;
        const timestamp = now();
        const actionTime = performance.now();
        if (view !== 'live' || actionTime - (lastAction.get(student.id) ?? -Infinity) < 400) return;
        const round = current(student);
        if (round < 0) return;
        const record = student.records[round];
        if (!((['start', 'dns'].includes(action) && record.status === 'pending') || (['arrive', 'dnf'].includes(action) && record.status === 'swimming'))) return;
        lastAction.set(student.id, actionTime);
        mutate(() => {
            if (action === 'start') { record.start = timestamp; record.status = 'swimming'; }
            else if (action === 'arrive') { record.finish = Math.max(timestamp, record.start); record.status = 'complete'; }
            else record.status = action;
        }, `${students.get(student.id).name} ${round + 1}회차 ${action === 'start' ? '출발' : action === 'arrive' ? '도착 기록 완료' : labels[action] + ' 처리'}.`);
    };
    $('live-cards').addEventListener('click', handleRecordAction);
    $('back-to-setup').addEventListener('click', () => {
        if (view !== 'live' || started()) return;
        session = null; persist(); setView('setup'); roster();
    });
    $('finish-session').addEventListener('click', () => {
        if (view !== 'live' || !session) return;
        const pending = records().filter(record => record.status === 'pending').length;
        const swimming = records().filter(record => record.status === 'swimming').length;
        $('finish-description').textContent = `아직 출발하지 않은 ${pending}개 회차는 미출발, 수영 중인 ${swimming}개 회차는 미완주로 기록합니다. 이미 입력한 기록은 유지됩니다.`;
        $('finish-dialog').showModal();
    });
    $('cancel-finish').addEventListener('click', () => $('finish-dialog').close());
    $('confirm-finish').addEventListener('click', () => {
        if (view !== 'live' || !session) return;
        $('finish-dialog').close();
        mutate(() => records().forEach(record => {
            if (record.status === 'pending') record.status = 'dns';
            else if (record.status === 'swimming') record.status = 'dnf';
        }), '세션을 종료했습니다.');
    });
    $('new-session').addEventListener('click', () => {
        if (view === 'results') $('new-session-dialog').showModal();
    });
    $('cancel-new-session').addEventListener('click', () => $('new-session-dialog').close());
    $('confirm-new-session').addEventListener('click', () => {
        if (view !== 'results') return;
        $('new-session-dialog').close();
        session = null; persist(); setView('setup'); roster();
        notify('새 세션을 설정해 주세요.');
    });
    $('export-results').addEventListener('click', () => {
        if (view !== 'results' || !session) return;
        const lines = [['학생', '회차', '거리(m)', '영법', '목표 인터벌(ms)', '상태', '경과 시간(ms)']];
        session.students.forEach(student => student.records.forEach((record, round) => lines.push([students.get(student.id).name, round + 1,
            session.config.distance, session.config.stroke, session.config.interval, labels[record.status] || record.status,
            record.status === 'complete' ? record.finish - record.start : ''])));
        const csv = '\uFEFF' + lines.map(line => line.map(value => {
            const text = String(value);
            const safe = /^\s*[=+\-@]/.test(text) || /^[\t\r\n]/.test(text) ? `'${text}` : text;
            return `"${safe.replace(/"/g, '""')}"`;
        }).join(',')).join('\r\n');
        const url = URL.createObjectURL(new Blob([csv], {type: 'text/csv;charset=utf-8;'}));
        const link = document.createElement('a'); link.href = url; link.download = `SSAMS-인터벌-${new Date().toISOString().slice(0, 10)}.csv`;
        document.body.append(link); link.click(); link.remove(); setTimeout(() => URL.revokeObjectURL(url), 1000);
        notify('CSV 다운로드를 요청했습니다. 학생별 회차 경과 시간과 완주 상태가 포함됩니다.');
    });

    const validSnapshot = value => {
        if (!value || !['live', 'results'].includes(value.view) || !validConfig(value.session?.config)) return false;
        const list = value.session.students;
        if (!Array.isArray(list) || list.length < 1 || list.length > students.size
            || !list.every(student => student && typeof student.id === 'string' && students.has(student.id))
            || new Set(list.map(student => student.id)).size !== list.length) return false;
        const timestamp = now();
        const validStudents = list.every(student => {
            if (!Array.isArray(student.records) || student.records.length !== value.session.config.repetitions) return false;
            let awaiting = false;
            let previousTime = 0;
            return student.records.every(record => {
                if (!record || !['pending', 'swimming', 'complete', 'dns', 'dnf'].includes(record.status)
                    || ![record.start, record.finish].every(time => time === null || (Number.isSafeInteger(time) && time > 0 && time <= timestamp + 1000))
                    || (['swimming', 'complete', 'dnf'].includes(record.status) ? record.start === null : record.start !== null)
                    || (record.status === 'complete' ? record.finish === null || record.finish < record.start : record.finish !== null)
                    || (awaiting && record.status !== 'pending')
                    || (record.start !== null && record.start < previousTime)) return false;
                if (record.status === 'pending' || record.status === 'swimming') awaiting = true;
                previousTime = record.finish ?? record.start ?? previousTime;
                return true;
            });
        });
        if (!validStudents) return false;
        const finished = list.every(student => student.records.every(record => labels[record.status]));
        return (value.view === 'results') === finished;
    };
    roster();
    setView('setup');
    try {
        const raw = sessionStorage.getItem(storageKey);
        if (raw) {
            const saved = JSON.parse(raw);
            if (saved.version !== 1 || !validSnapshot(saved)) throw new Error('Invalid interval session');
            const {distance, stroke, interval, repetitions} = saved.session.config;
            session = {config: {distance, stroke, interval, repetitions}, students: saved.session.students.map(student => ({id: student.id,
                records: student.records.map(({status, start, finish}) => ({status, start, finish}))}))};
            view = saved.view;
            selected = session.students.map(student => student.id);
            const value = session.config;
            $('distance').value = value.distance; $('stroke').value = value.stroke;
            $('interval-minutes').value = Math.floor(value.interval / 60000); $('interval-seconds').value = value.interval / 1000 % 60;
            $('repetitions').value = value.repetitions;
            persist(); roster(); renderSession(); notify('이 탭에 임시 보관된 세션을 복원했습니다.');
        }
    } catch {
        session = null;
        persist();
        setView('setup');
        roster();
        notify('이전 세션을 복원하지 못했습니다. 새 세션을 설정해 주세요.');
    }
    setInterval(tick, 100);
})();
