(() => {
    const copy = document.querySelector('[data-password-copy]');
    const password = document.getElementById('reset-password');
    const status = document.querySelector('[data-copy-status]');
    copy?.addEventListener('click', async () => {
        try {
            await navigator.clipboard.writeText(password.value);
            status.textContent = document.documentElement.lang === 'en' ? status.dataset.successEn : status.dataset.successKo;
        } catch (_) {
            password.focus();
            password.select();
            status.textContent = document.documentElement.lang === 'en' ? status.dataset.failureEn : status.dataset.failureKo;
        }
    });
})();
