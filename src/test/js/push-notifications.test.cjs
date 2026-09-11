const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const script = readFileSync(path.join(__dirname, '../../main/resources/static/js/push-notifications.js'), 'utf8');
const worker = readFileSync(path.join(__dirname, '../../main/resources/static/service-worker.js'), 'utf8');
const flush = () => new Promise(resolve => setImmediate(resolve));

function browser({subscribed = false, configured = true, existing = false, failMethod} = {}) {
    const calls = [];
    const listeners = {};
    const toggle = {checked: false, disabled: true, addEventListener: (type, listener) => listeners[type] = listener};
    const status = {};
    const dataset = Object.fromEntries(['loading', 'on', 'off', 'blocked', 'unsupported', 'install', 'unavailable',
        'error', 'enableError', 'disableError', 'cleanupError', 'permission']
        .map(value => ['status' + value[0].toUpperCase() + value.slice(1), value]));
    function subscription() {
        return {
            toJSON: () => ({endpoint: 'https://push.example/device', keys: {p256dh: 'public', auth: 'secret'}}),
            unsubscribe: async () => { calls.push('unsubscribe'); current = null; return true; }
        };
    }
    let current = existing ? subscription() : null;
    const registration = {pushManager: {
        getSubscription: async () => current,
        subscribe: async () => { calls.push('subscribe'); current = subscription(); return current; }
    }};
    const notification = {
        permission: 'granted',
        requestPermission: async () => { calls.push('permission'); return 'granted'; }
    };
    vm.runInNewContext(script, {
        window: {isSecureContext: true, PushManager: {}, Notification: notification,
            matchMedia: () => ({matches: false})},
        Notification: notification,
        navigator: {userAgent: 'Test browser', serviceWorker: {
            register: async () => registration, ready: Promise.resolve(registration)
        }},
        document: {
            querySelector: selector => selector === '[data-push-settings]' ? {dataset} : {content: 'csrf'},
            getElementById: id => id === 'notice-push-toggle' ? toggle : status
        },
        Uint8Array, atob,
        fetch: async (_url, options) => {
            calls.push(options.method);
            return {ok: options.method !== failMethod,
                json: async () => ({configured, subscribed, publicKey: 'AQID'})};
        }
    });
    return {calls, toggle, status, change: enabled => { toggle.checked = enabled; listeners.change(); }};
}

test('서버 연결이 없는 기존 브라우저 구독은 페이지 조회만으로 다시 연결하지 않는다', async () => {
    // given: 이전 계정의 브라우저 구독만 남아 있는 기기
    const page = browser({existing: true});

    // when: 알림 설정 화면의 초기 조회를 완료
    await flush();

    // then: 권한 요청·구독 등록 없이 꺼짐 상태로 표시
    assert.deepEqual(page.calls, ['GET']);
    assert.equal(page.toggle.checked, false);
    assert.equal(page.status.textContent, 'off');
});

test('명시적으로 켜면 이전 브라우저 구독을 해제한 뒤 새 기기를 서버에 등록한다', async () => {
    // given: 서버 연결은 없고 이전 브라우저 구독만 남아 있는 기기
    const page = browser({existing: true});
    await flush();

    // when: 사용자가 알림 스위치를 켬
    page.change(true);
    await flush();

    // then: 새 구독을 저장하고 켜짐 상태로 표시
    assert.deepEqual(page.calls, ['GET', 'permission', 'GET', 'unsubscribe', 'subscribe', 'POST']);
    assert.equal(page.toggle.checked, true);
    assert.equal(page.status.textContent, 'on');
});

test('서버 저장이 실패하면 새 브라우저 구독도 해제한다', async () => {
    // given: 기기 등록 POST가 실패하는 서버
    const page = browser({failMethod: 'POST'});
    await flush();

    // when: 알림 켜기를 시도
    page.change(true);
    await flush();

    // then: 실패한 등록 뒤 브라우저 구독을 제거하고 켜짐으로 표시하지 않음
    assert.deepEqual(page.calls, ['GET', 'permission', 'GET', 'subscribe', 'POST', 'unsubscribe']);
    assert.equal(page.toggle.checked, false);
    assert.equal(page.status.textContent, 'enableError');
});

test('알림을 끌 때 서버 발송 대상에서 먼저 제거한 뒤 브라우저 구독을 해제한다', async () => {
    // given: 서버와 브라우저 모두 알림이 켜진 기기
    const page = browser({subscribed: true, existing: true});
    await flush();

    // when: 사용자가 알림을 끔
    page.change(false);
    await flush();

    // then: 서버 제거 후 브라우저를 해제하고 꺼짐 상태로 표시
    assert.deepEqual(page.calls, ['GET', 'DELETE', 'unsubscribe']);
    assert.equal(page.toggle.checked, false);
    assert.equal(page.status.textContent, 'off');
});

test('서버 해제가 실패하면 알림을 껐다고 표시하지 않는다', async () => {
    // given: 기기 해제 DELETE가 실패하는 서버와 활성 구독
    const page = browser({subscribed: true, existing: true, failMethod: 'DELETE'});
    await flush();

    // when: 알림 끄기를 시도
    page.change(false);
    await flush();

    // then: 서버의 기존 연결을 켜짐으로 유지하고 실패를 알림
    assert.deepEqual(page.calls, ['GET', 'DELETE']);
    assert.equal(page.toggle.checked, true);
    assert.equal(page.status.textContent, 'disableError');
});

test('발송 설정이 준비되지 않은 서버에서는 권한을 요청하지 않고 스위치를 비활성화한다', async () => {
    // given: 발송 키가 설정되지 않은 서버
    const page = browser({configured: false});

    // when: 알림 설정을 조회
    await flush();

    // then: 브라우저 권한을 요청하지 않고 준비 중 안내를 표시
    assert.deepEqual(page.calls, ['GET']);
    assert.equal(page.toggle.disabled, true);
    assert.equal(page.status.textContent, 'unavailable');
});

function serviceWorker(clients = {}) {
    const listeners = {};
    const notifications = [];
    vm.runInNewContext(worker, {URL, self: {
        location: {origin: 'https://ssams.example'},
        addEventListener: (type, listener) => listeners[type] = listener,
        registration: {showNotification: async (title, options) => notifications.push({title, ...options})},
        clients
    }});
    return {notifications, async emit(type, values) {
        let work;
        listeners[type]({...values, waitUntil: promise => work = promise});
        await work;
    }};
}

test('푸시 잠금 화면에는 임의의 제목·본문을 노출하지 않고 일반 안내만 표시한다', async () => {
    // given: 개인정보가 담긴 제목·본문을 포함하는 푸시
    const sw = serviceWorker();

    // when: 유효한 공지 상세 경로로 푸시 수신
    await sw.emit('push', {data: {json: () => ({url: '/parent/children/1/notices/2', title: '학생 이름', body: '개인 정보'})}});

    // then: 고정된 앱 이름과 일반 안내만 표시
    assert.equal(sw.notifications.length, 1);
    assert.equal(sw.notifications[0].title, 'Grow Up');
    assert.equal(sw.notifications[0].body, '새 공지가 등록됐어요.');
});

test('외부 또는 변조된 공지 주소의 푸시는 알림으로 표시하지 않는다', async () => {
    // given: 외부 주소·경로 탐색·추가 쿼리를 포함한 푸시
    const sw = serviceWorker();
    const urls = ['https://evil.example', '//evil.example', '/parent/children/1/../notices/2',
        '/parent/children/1/notices/2?next=https://evil.example', '/parent/children/01/notices/2'];

    // when: 각 잘못된 주소로 푸시를 수신
    for (const url of urls) await sw.emit('push', {data: {json: () => ({url})}});

    // then: 알림을 만들지 않음
    assert.equal(sw.notifications.length, 0);
});

test('알림 클릭은 같은 서비스의 기존 창을 해당 공지로 이동하고 포커스한다', async () => {
    // given: 이미 열려 있는 앱 창
    const calls = [];
    const sw = serviceWorker({
        matchAll: async () => [{url: 'https://ssams.example/parent', navigate: async url => {
            calls.push(url); return {focus: async () => calls.push('focus')};
        }}],
        openWindow: async url => calls.push('new:' + url)
    });

    // when: 새 공지 알림을 클릭
    await sw.emit('notificationclick', {notification: {data: {url: '/parent/children/1/notices/2'}, close() {}}});

    // then: 기존 창을 공지 상세로 이동하고 앞으로 표시
    assert.deepEqual(calls, ['https://ssams.example/parent/children/1/notices/2', 'focus']);
});

test('기존 창이 없으면 알림 클릭으로 새 공지 창을 연다', async () => {
    // given: 열려 있는 앱 창이 없는 브라우저
    const opened = [];
    const sw = serviceWorker({matchAll: async () => [], openWindow: async url => opened.push(url)});

    // when: 새 공지 알림을 클릭
    await sw.emit('notificationclick', {notification: {data: {url: '/parent/children/1/notices/2'}, close() {}}});

    // then: 해당 공지 주소로 새 창을 열어 기존 서버 인증·권한 검사를 거치게 함
    assert.deepEqual(opened, ['https://ssams.example/parent/children/1/notices/2']);
});
