(() => {
    const form = document.querySelector('[data-record-filters-auto-submit]');
    if (!form) return;

    form.addEventListener('change', (event) => {
        if (event.target instanceof HTMLSelectElement) form.requestSubmit();
    });
    form.querySelector('button[type="submit"]').hidden = true;
})();
