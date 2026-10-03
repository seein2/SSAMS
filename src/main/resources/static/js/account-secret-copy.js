(() => {
    const copy = document.querySelector('[data-secret-copy]');
    if (!copy) return;

    const panel = copy.closest('.child-secret-panel');
    const value = panel.querySelector(copy.dataset.copyTarget);
    const status = panel.querySelector('[data-copy-status]');
    copy.addEventListener('click', async () => {
        try {
            await navigator.clipboard.writeText(value.value ?? value.textContent);
            status.textContent = document.documentElement.lang === 'en' ? status.dataset.successEn : status.dataset.successKo;
        } catch (_) {
            if (value instanceof HTMLInputElement) {
                value.focus();
                value.select();
            } else {
                const range = document.createRange();
                range.selectNodeContents(value);
                const selection = window.getSelection();
                selection.removeAllRanges();
                selection.addRange(range);
            }
            status.textContent = document.documentElement.lang === 'en' ? status.dataset.failureEn : status.dataset.failureKo;
        }
    });
})();
