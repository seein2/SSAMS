(() => {
    'use strict';

    const storageKey = 'ssams.theme';
    const root = document.documentElement;
    let preference = null;
    const isTheme = value => value === 'light' || value === 'dark';

    function readPreference() {
        try {
            const value = window.localStorage.getItem(storageKey);
            return isTheme(value) ? value : null;
        } catch (_) {
            // 저장소 접근이 차단돼도 현재 화면에서 선택한 모드는 유지한다.
            return preference;
        }
    }

    function applyTheme() {
        const theme = preference || 'light';
        root.dataset.theme = theme;
        const themeColor = document.querySelector('meta[name="theme-color"]');
        if (themeColor) themeColor.content = theme === 'dark' ? '#0b121c' : '#2563eb';
        document.querySelectorAll('[data-theme-choice]').forEach(input => {
            input.checked = input.value === theme;
            input.disabled = false;
        });
    }

    // 첫 화면이 그려지기 전에 적용하므로 페이지 이동 시 밝은 화면이 먼저 나타나지 않는다.
    preference = readPreference();
    applyTheme();
    document.addEventListener('DOMContentLoaded', applyTheme);
    function saveChoice(input) {
        if (!input.matches('[data-theme-choice]') || !input.checked || !isTheme(input.value)) return;
        preference = input.value;
        applyTheme();
        let saved = true;
        try {
            window.localStorage.setItem(storageKey, preference);
        } catch (_) {
            saved = false;
        }
        const status = document.querySelector('[data-theme-status]');
        if (status) status.textContent = saved ? status.dataset.saved : status.dataset.unsaved;
    }
    document.addEventListener('change', event => saveChoice(event.target));
    document.addEventListener('click', event => {
        // 기본 라이트모드를 다시 눌러도 명시적인 선택으로 저장한다
        if (!preference) saveChoice(event.target);
    });
    window.addEventListener('storage', event => {
        if (event.key !== storageKey && event.key !== null) return;
        preference = readPreference();
        applyTheme();
    });
    window.addEventListener('pageshow', event => {
        if (!event.persisted) return;
        preference = readPreference();
        applyTheme();
    });
})();
