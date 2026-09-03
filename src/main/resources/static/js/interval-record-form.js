(() => {
    const form = document.querySelector('[data-interval-form]');
    if (!form) return;

    const inputs = Array.from(form.querySelectorAll('input:not([type="hidden"]), select'));
    const valueOf = input => input.type === 'checkbox' ? input.checked : input.value;
    const initial = inputs.map(valueOf);
    let dirty = false;
    const synchronize = () => {
        dirty = form.dataset.submitFailed === 'true'
            || inputs.some((input, index) => valueOf(input) !== initial[index]);
    };
    form.addEventListener('input', synchronize);
    form.addEventListener('change', synchronize);
    window.addEventListener('beforeunload', event => {
        if (dirty && form.dataset.submitting !== 'true') {
            event.preventDefault();
            event.returnValue = '';
        }
    });
    window.addEventListener('pageshow', synchronize);
    form.querySelector('[role="alert"][tabindex="-1"]')?.focus();
    synchronize();
})();
