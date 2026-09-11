const noticePath = /^\/parent\/children\/[1-9][0-9]{0,18}\/notices\/[1-9][0-9]{0,18}$/;

function noticeUrl(value) {
    if (typeof value !== 'string' || !noticePath.test(value)) return null;
    const url = new URL(value, self.location.origin);
    return url.origin === self.location.origin ? url.href : null;
}

self.addEventListener('push', event => {
    let payload;
    try {
        payload = event.data.json();
    } catch (_) {
        return;
    }
    const url = noticeUrl(payload?.url);
    if (!url) return;

    // 잠금 화면에는 공지 제목·학생 이름 등 원문을 표시하지 않는다.
    const body = payload.body === 'A new notice has been posted.'
        ? 'A new notice has been posted.' : '새 공지가 등록됐어요.';
    event.waitUntil(self.registration.showNotification('Grow Up', {
        body,
        icon: '/images/app-icon-192.png',
        badge: '/images/app-icon-192.png',
        tag: `notice-${new URL(url).pathname.split('/').pop()}`,
        data: {url: new URL(url).pathname}
    }));
});

self.addEventListener('notificationclick', event => {
    event.notification.close();
    const url = noticeUrl(event.notification.data?.url);
    if (!url) return;

    event.waitUntil((async () => {
        const windows = await self.clients.matchAll({type: 'window', includeUncontrolled: true});
        for (const client of windows) {
            if (new URL(client.url).origin !== self.location.origin) continue;
            try {
                const navigated = await client.navigate(url);
                if (navigated) {
                    await navigated.focus();
                    return;
                }
            } catch (_) {
                // 닫히거나 이동 중인 창을 사용할 수 없으면 다음 창 또는 새 창으로 연다.
            }
        }
        await self.clients.openWindow(url);
    })());
});
