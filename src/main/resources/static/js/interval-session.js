(() => {
    const $ = id => document.getElementById(id);
    const form = $('session-setup-form');
    if (!form) return;

    const students = new Map(Array.from($('session-students').options)
        .filter(option => /^[1-9]\d*$/.test(option.value))
        .map((option, index) => [option.value, {name: option.textContent, color: index % 6}]));
    const strokes = new Set(Array.from($('stroke').options, option => option.value));
    const storageKey = `ssams.interval-session.v1:${form.dataset.sessionOwner}`;
    const pendingPrefix = `ssams.interval-result.pending.v1:${form.dataset.sessionOwner}:`;
    const resultsUrl = form.dataset.resultsUrl;
    const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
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
    const lastAction = new Map();
    const pendingResults = new Map();
    const savingResults = new Set();
    const saveErrors = new Map();
    const newSessionId = () => {
        if (crypto.randomUUID) return crypto.randomUUID();
        const bytes = crypto.getRandomValues(new Uint8Array(16));
        bytes[6] = (bytes[6] & 15) | 64;
        bytes[8] = (bytes[8] & 63) | 128;
        const hex = Array.from(bytes, value => value.toString(16).padStart(2, '0')).join('');
        return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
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
        } catch {
            // 브라우저 저장소를 사용할 수 없어도 현재 세션의 측정은 계속한다.
        }
    };
    const resultPayload = value => ({clientSessionId: value.clientSessionId, completedAt: value.completedAt,
        config: value.config, students: value.students.map(student => ({id: student.id, records: student.records}))});
    const queueResult = payload => {
        pendingResults.set(payload.clientSessionId, payload);
        try {
            localStorage.setItem(pendingPrefix + payload.clientSessionId, JSON.stringify(payload));
            return true;
        } catch {
            return false;
        }
    };
    const renderNewSessionDialog = () => {
        const canContinue = Boolean(session.resultId) || queueResult(resultPayload(session));
        $('new-session-description').textContent = session.resultId
            ? '저장한 결과는 ‘인터벌’에서 다시 볼 수 있습니다.'
            : canContinue ? '아직 저장이 완료되지 않았습니다. 현재 결과를 보관하고, 연결되면 다시 저장합니다.'
            : '결과를 아직 저장하지 못했습니다. 결과 저장을 완료한 뒤 새 세션을 시작해 주세요.';
        $('confirm-new-session').disabled = !canContinue;
    };
    const renderSaveState = () => {
        $('pending-results').hidden = pendingResults.size === 0;
        $('pending-results-description').textContent = `${pendingResults.size}개 세션의 저장이 완료되지 않았습니다. 연결 상태를 확인한 뒤 다시 저장해 주세요.`;
        $('retry-pending-results').disabled = savingResults.size > 0;
        if (view !== 'results' || !session) return;
        const saving = savingResults.has(session.clientSessionId);
        $('saved-result-link').hidden = !session.resultId;
        if (session.resultId) $('saved-result-link').href = `${resultsUrl}/${session.resultId}`;
        $('save-result').hidden = Boolean(session.resultId) || saving;
        $('result-save-status').textContent = session.resultId ? '저장 완료'
            : saving ? '결과 저장 중…' : saveErrors.get(session.clientSessionId) || '결과를 저장해 주세요.';
        $('result-save-status').classList.toggle('is-error', !saving && !session.resultId);
        if ($('new-session-dialog').open) renderNewSessionDialog();
    };
    const saveResult = async payload => {
        const id = payload.clientSessionId;
        if (savingResults.has(id)) return;
        savingResults.add(id);
        saveErrors.delete(id);
        renderSaveState();
        const controller = new AbortController();
        const timeout = setTimeout(() => controller.abort(), 15000);
        try {
            const response = await fetch(resultsUrl, {
                method: 'POST', credentials: 'same-origin', cache: 'no-store', redirect: 'error', signal: controller.signal,
                headers: {'Content-Type': 'application/json', 'Accept': 'application/json',
                    [document.querySelector('meta[name="_csrf_header"]').content]: document.querySelector('meta[name="_csrf"]').content},
                body: JSON.stringify(payload)
            });
            if (!response.ok || response.redirected) {
                const message = [401, 403].includes(response.status)
                    ? '로그인 상태를 확인한 뒤 다시 저장해 주세요.'
                    : [400, 409].includes(response.status) ? '결과를 저장하지 못했습니다. 현재 결과를 유지한 채 관리자에게 문의해 주세요.'
                    : '저장하지 못했습니다. 연결 상태를 확인한 뒤 다시 저장해 주세요.';
                throw new Error(message);
            }
            const saved = await response.json();
            if (typeof saved.id !== 'string' || !/^[1-9]\d*$/.test(saved.id)) throw new Error('Invalid result response');
            pendingResults.delete(id);
            try { localStorage.removeItem(pendingPrefix + id); } catch { /* 재시도해도 서버에는 같은 결과가 한 번만 저장된다. */ }
            if (session?.clientSessionId === id) {
                session.resultId = saved.id;
                session.resultSource = resultsUrl;
                persist();
            }
        } catch (error) {
            saveErrors.set(id, error.message?.startsWith('로그인') || error.message?.startsWith('결과를 저장하지')
                ? error.message : '저장하지 못했습니다. 연결 상태를 확인한 뒤 다시 저장해 주세요.');
        } finally {
            clearTimeout(timeout);
            savingResults.delete(id);
            renderSaveState();
        }
    };
    const retryPendingResults = async () => {
        try {
            for (let index = 0; index < localStorage.length; index++) {
                const key = localStorage.key(index);
                if (!key?.startsWith(pendingPrefix)) continue;
                try {
                    const payload = JSON.parse(localStorage.getItem(key));
                    if (uuidPattern.test(payload?.clientSessionId) && key === pendingPrefix + payload.clientSessionId
                        && Number.isSafeInteger(payload.completedAt) && validConfig(payload.config)
                        && Array.isArray(payload.students) && payload.students.length > 0 && payload.students.length <= 1000
                        && payload.students.every(student => /^[1-9]\d*$/.test(student.id) && Array.isArray(student.records)
                            && student.records.length === payload.config.repetitions && student.records.every(record => labels[record.status]))) {
                        pendingResults.set(payload.clientSessionId, payload);
                    }
                } catch { /* 손상된 한 항목이 다른 결과의 저장을 막지 않게 한다. */ }
            }
        } catch { /* 저장소를 읽을 수 없으면 현재 화면에서 보관 중인 결과부터 재시도한다. */ }
        renderSaveState();
        for (const payload of pendingResults.values()) await saveResult(payload);
    };
    const saveCurrentResult = () => {
        if (view !== 'results' || !session || session.resultId) return;
        const payload = resultPayload(session);
        queueResult(payload);
        void saveResult(payload);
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
        $('session-live-actions').hidden = view !== 'live';
        if (stageChanged) {
            window.scrollTo({top: 0, behavior: 'instant'});
            $('session-heading').setAttribute('tabindex', '-1');
            $('session-heading').focus({preventScroll: true});
        }
        return stageChanged;
    };
    const roster = () => {
        $('selected-count').textContent = `${selected.length}명 선택${selected.length > 1000 ? ' · 최대 1,000명' : ''}`;
        $('selected-roster').innerHTML = selected.map((id, index) => `<div class="session-roster-row is-selected">
                <label class="session-student-select"><input type="checkbox" data-student-select="${id}" checked>
                <span class="session-avatar" data-color="${students.get(id).color}">${escape(students.get(id).name.slice(-2))}</span><span>${escape(students.get(id).name)}<small>${index + 1}번째 출발</small></span></label>
                <div class="session-order-controls"><span class="session-order-number">${String(index + 1).padStart(2, '0')}</span>
                <button type="button" class="button secondary compact-button" data-action="move-up" data-student="${id}" aria-label="${escape(students.get(id).name)} 출발 순서 위로" ${index <= 0 ? 'disabled' : ''}>↑</button>
                <button type="button" class="button secondary compact-button" data-action="move-down" data-student="${id}" aria-label="${escape(students.get(id).name)} 출발 순서 아래로" ${index === selected.length - 1 ? 'disabled' : ''}>↓</button></div></div>`).join('');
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
        $('prepare-session').disabled = selected.length === 0 || selected.length > 1000;
    };
    const recordCell = record => {
        if (!labels[record.status]) return `<span class="session-record-empty ${record.status === 'swimming' ? 'is-swimming' : ''}">${record.status === 'swimming' ? '측정 중' : '—'}</span>`;
        return `<span class="session-record-cell is-${record.status}"><strong>${record.status === 'complete' ? timer(record.finish - record.start) : labels[record.status]}</strong></span>`;
    };
    const table = () => `<table class="session-record-table"><caption class="visually-hidden">학생별 회차 경과 시간과 완주 상태</caption>
        <thead><tr><th scope="col">학생</th>${Array.from({length: session.config.repetitions}, (_, index) => `<th scope="col">${index + 1}회차</th>`).join('')}<th scope="col">평균 기록</th></tr></thead>
        <tbody>${session.students.map(student => {
            const completed = student.records.filter(record => record.status === 'complete');
            const average = completed.length ? timer(completed.reduce((sum, record) => sum + record.finish - record.start, 0) / completed.length) : '—';
            return `<tr><th scope="row">${escape(student.name || students.get(student.id)?.name || '학생 이름 확인 필요')}</th>${student.records.map(record => `<td>${recordCell(record)}</td>`).join('')}<td class="session-average">${average}</td></tr>`;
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
            const profile = {name: student.name || students.get(student.id)?.name || '학생 이름 확인 필요',
                color: students.get(student.id)?.color ?? index % 6};
            const name = escape(profile.name);
            const round = current(student);
            const swimming = round >= 0 && student.records[round].status === 'swimming';
            const done = round < 0;
            return `<article class="session-student-card ${done ? 'is-complete' : swimming ? 'is-swimming' : 'is-waiting'}">
                <div class="session-card-heading"><span class="session-avatar" data-color="${profile.color}">${escape(profile.name.slice(-2))}</span><div><h3>${name}</h3><small>${String(index + 1).padStart(2, '0')}번째 출발</small></div><span class="session-state-badge">${done ? '완료' : swimming ? '수영 중' : '출발 대기'}</span></div>
                <p class="session-current-label">${done ? `${value.repetitions}회차 종료` : `${round + 1}회차`} <span>/ ${value.repetitions}회</span></p><div class="session-clock" data-elapsed="${student.id}" aria-label="${name} 현재 회차 경과 시간">00:00.0</div>
                <div class="session-card-actions">
                ${done ? '<button type="button" class="button secondary session-main-action is-finished" disabled>기록 완료 ✓</button>' : `<button type="button" class="button ${swimming ? 'primary' : 'secondary'} session-main-action ${swimming ? 'is-arrive' : 'is-start'}" data-action="${swimming ? 'arrive' : 'start'}" data-student="${student.id}" aria-label="${name} ${round + 1}회차 ${swimming ? '도착' : '출발'}">${swimming ? '도착' : '출발'}<span>${swimming ? '기록하기' : '타이머 시작'}</span></button><button type="button" class="button secondary session-skip-action" data-action="${swimming ? 'dnf' : 'dns'}" data-student="${student.id}" aria-label="${name} ${round + 1}회차 ${swimming ? '미완주' : '미출발'} 처리">${swimming ? '미완주 처리' : '이번 회차 미출발'}</button>`}
                </div></article>`;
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
    const mutate = change => {
        change();
        if (records().every(record => labels[record.status])) {
            view = 'results';
            session.completedAt = Math.max(now(), ...records().map(record => record.finish ?? record.start ?? 0));
        }
        persist();
        renderSession();
        saveCurrentResult();
    };
    const createSession = () => {
        const value = config();
        session = {clientSessionId: newSessionId(), config: value, students: selected.map(id => ({id, name: students.get(id).name,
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
    ['interval-minutes', 'interval-seconds'].forEach(id => $(id).addEventListener('input', () => {
        $('interval-seconds').setCustomValidity('');
    }));
    form.addEventListener('submit', event => {
        event.preventDefault();
        if (view !== 'setup') return;
        const value = config();
        $('interval-seconds').setCustomValidity(value.interval === 0 ? '목표 인터벌은 1초 이상으로 입력해 주세요.' : '');
        if (!form.reportValidity() || !selected.length || selected.length > 1000 || !validConfig(value)) return;
        createSession();
        persist();
        renderSession();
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
        });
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
        }));
    });
    $('new-session').addEventListener('click', () => {
        if (view !== 'results') return;
        renderNewSessionDialog();
        $('new-session-dialog').showModal();
    });
    $('cancel-new-session').addEventListener('click', () => $('new-session-dialog').close());
    $('confirm-new-session').addEventListener('click', () => {
        if (view !== 'results') return;
        if (!session.resultId && !queueResult(resultPayload(session))) return;
        $('new-session-dialog').close();
        session = null; persist(); setView('setup'); roster();
        renderSaveState();
    });
    $('save-result').addEventListener('click', saveCurrentResult);
    $('retry-pending-results').addEventListener('click', () => void retryPendingResults());
    window.addEventListener('online', () => void retryPendingResults());
    const validSnapshot = value => {
        if (!value || !['live', 'results'].includes(value.view) || !validConfig(value.session?.config)) return false;
        if ((value.session.clientSessionId !== undefined && !uuidPattern.test(value.session.clientSessionId))
            || (value.session.resultId !== undefined && (typeof value.session.resultId !== 'string' || !/^[1-9]\d*$/.test(value.session.resultId)))
            || (value.session.completedAt !== undefined && (!Number.isSafeInteger(value.session.completedAt) || value.session.completedAt < 1))) return false;
        const list = value.session.students;
        if (!Array.isArray(list) || list.length < 1 || list.length > 1000
            || !list.every(student => student && typeof student.id === 'string' && /^[1-9]\d{0,18}$/.test(student.id)
                && (value.view === 'results' || students.has(student.id))
                && (student.name === undefined || (typeof student.name === 'string' && student.name.length > 0 && student.name.length <= 200)))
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
            session = {clientSessionId: saved.session.clientSessionId || newSessionId(),
                completedAt: saved.session.completedAt,
                resultId: saved.session.resultSource === resultsUrl ? saved.session.resultId : undefined,
                resultSource: saved.session.resultSource === resultsUrl ? resultsUrl : undefined,
                config: {distance, stroke, interval, repetitions}, students: saved.session.students.map(student => ({id: student.id,
                name: student.name || students.get(student.id)?.name,
                records: student.records.map(({status, start, finish}) => ({status, start, finish}))}))};
            view = saved.view;
            if (view === 'results' && !session.completedAt) session.completedAt = Math.max(now(), ...records().map(record => record.finish ?? record.start ?? 0));
            selected = session.students.map(student => student.id).filter(id => students.has(id));
            const value = session.config;
            $('distance').value = value.distance; $('stroke').value = value.stroke;
            $('interval-minutes').value = Math.floor(value.interval / 60000); $('interval-seconds').value = value.interval / 1000 % 60;
            $('repetitions').value = value.repetitions;
            persist(); roster(); renderSession();
        }
    } catch {
        session = null;
        persist();
        setView('setup');
        roster();
    }
    if (view === 'results' && !session.resultId) queueResult(resultPayload(session));
    void retryPendingResults();
    renderSaveState();
    setInterval(tick, 100);
})();
