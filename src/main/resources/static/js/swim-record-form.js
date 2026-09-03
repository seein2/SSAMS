(() => {
    const batch = document.querySelector('[data-record-batch]');
    const edit = document.querySelector('[data-record-edit]');
    const form = batch || edit;
    if (!form) return;

    const rows = batch ? Array.from(batch.querySelectorAll('[data-record-row]')) : [];
    const editInputs = edit ? Array.from(edit.querySelectorAll('input:not([type="hidden"]), select')) : [];
    const editInitial = editInputs.map(input => input.value);
    let dirty = false;
    let submitting = false;

    const synchronize = () => {
        dirty = form.dataset.submitFailed === 'true' || (batch
            ? rows.some(row => row.querySelector('[data-record-time]').value !== (row.dataset.initialTime || ''))
            : editInputs.some((input, index) => input.value !== editInitial[index]));
    };
    form.addEventListener('input', synchronize);
    form.addEventListener('change', synchronize);
    form.addEventListener('submit', event => {
        if (event.defaultPrevented) return;
        if (submitting) {
            event.preventDefault();
            return;
        }
        submitting = true;
        form.setAttribute('aria-busy', 'true');
        form.querySelectorAll('button[type="submit"]').forEach(button => button.setAttribute('aria-disabled', 'true'));
    });
    document.querySelector('[data-record-filters]')?.addEventListener('submit', event => {
        if (dirty && !window.confirm(form.dataset.unsavedMessage)) {
            event.preventDefault();
            return;
        }
        submitting = true;
    });
    window.addEventListener('beforeunload', event => {
        if (dirty && !submitting) {
            event.preventDefault();
            event.returnValue = '';
        }
    });
    window.addEventListener('pageshow', () => {
        submitting = false;
        form.removeAttribute('aria-busy');
        form.querySelectorAll('button[type="submit"]').forEach(button => button.removeAttribute('aria-disabled'));
        synchronize();
    });
    synchronize();
})();
