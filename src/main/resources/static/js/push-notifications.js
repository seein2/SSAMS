(() => {
    const settings = document.querySelector('[data-push-settings]');
    if (!settings) return;

    const toggle = document.getElementById('notice-push-toggle');
    const status = document.getElementById('notice-push-status');
    const api = '/parent/push-subscription';
    let registration;
    let server;

    function show(state, checked = false, disabled = false) {
        toggle.checked = checked;
        toggle.disabled = disabled;
        status.textContent = settings.dataset['status' + state[0].toUpperCase() + state.slice(1)];
    }

    async function request(method, body) {
        const headers = {Accept: 'application/json'};
        if (method !== 'GET') {
            headers[document.querySelector('meta[name="_csrf_header"]').content] =
                document.querySelector('meta[name="_csrf"]').content;
        }
        if (body) headers['Content-Type'] = 'application/json';
        const response = await fetch(api, {
            method, headers, credentials: 'same-origin', cache: 'no-store', redirect: 'error',
            ...(body ? {body: JSON.stringify(body)} : {})
        });
        if (!response.ok) throw new Error('Push settings request failed');
        return method === 'GET' ? response.json() : undefined;
    }

    function applicationKey(value) {
        const padded = value + '='.repeat((4 - value.length % 4) % 4);
        return Uint8Array.from(atob(padded.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
    }

    function needsHomeScreenInstallation() {
        const ios = /iPad|iPhone|iPod/.test(navigator.userAgent)
                || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
        return ios && !window.matchMedia('(display-mode: standalone)').matches && !navigator.standalone;
    }

    async function initialize() {
        if (needsHomeScreenInstallation()) {
            show('install', false, true);
            return;
        }
        if (!window.isSecureContext || !('serviceWorker' in navigator)
                || !('PushManager' in window) || !('Notification' in window)) {
            show('unsupported', false, true);
            return;
        }
        try {
            server = await request('GET');
            if (!server.configured) {
                show('unavailable', false, true);
                return;
            }
            await navigator.serviceWorker.register('/service-worker.js', {scope: '/'});
            registration = await navigator.serviceWorker.ready;
            const subscription = await registration.pushManager.getSubscription();
            if (server.subscribed && (!subscription || Notification.permission !== 'granted')) {
                // 브라우저에서 이미 해제된 기기는 서버의 발송 대상에서도 제거한다.
                await request('DELETE');
                server.subscribed = false;
            }
            if (Notification.permission === 'denied') {
                show('blocked', false, true);
                return;
            }
            // 다른 계정의 기기 연결을 화면 조회만으로 다시 등록하지 않는다.
            show(server.subscribed && !!subscription ? 'on' : 'off', server.subscribed && !!subscription);
        } catch (_) {
            show('error', false, true);
        }
    }

    async function enable() {
        let subscription;
        try {
            // iOS에서도 사용자 클릭 안에서 권한 요청을 시작한다.
            const permission = await Notification.requestPermission();
            if (permission !== 'granted') {
                show(permission === 'denied' ? 'blocked' : 'permission', false, permission === 'denied');
                return;
            }
            server = await request('GET');
            if (!server.configured) {
                show('unavailable', false, true);
                return;
            }
            subscription = await registration.pushManager.getSubscription();
            if (subscription && !server.subscribed) {
                if (!await subscription.unsubscribe()) throw new Error('Could not clear previous subscription');
                subscription = null;
            }
            subscription = subscription || await registration.pushManager.subscribe({
                userVisibleOnly: true, applicationServerKey: applicationKey(server.publicKey)
            });
            const {endpoint, keys} = subscription.toJSON();
            await request('POST', {endpoint, p256dh: keys.p256dh, auth: keys.auth});
            server.subscribed = true;
            show('on', true);
        } catch (_) {
            // 서버 저장이 실패하면 이 브라우저도 수신 연결을 남기지 않는다.
            if (subscription) await subscription.unsubscribe().catch(() => {});
            show('enableError');
        }
    }

    async function disable() {
        try {
            await request('DELETE');
            server.subscribed = false;
        } catch (_) {
            show('disableError', true);
            return;
        }
        try {
            const subscription = await registration.pushManager.getSubscription();
            if (subscription && !await subscription.unsubscribe()) throw new Error('Could not unsubscribe browser');
            show('off');
        } catch (_) {
            // 서버에서는 이미 해제되었으므로 스위치를 다시 켜지 않는다.
            show('cleanupError');
        }
    }

    toggle.addEventListener('change', () => {
        const enabled = toggle.checked;
        show('loading', enabled, true);
        if (enabled) enable();
        else disable();
    });

    initialize();
})();
