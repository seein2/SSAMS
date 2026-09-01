(() => {
    const forms = document.querySelectorAll('form[data-submit-once]');

    const submitStatus = (form) => {
        const targetId = form.dataset.submitStatusTarget;
        return targetId ? document.getElementById(targetId) : null;
    };

    const submitters = (form) => Array.from(form.elements).filter((control) => (
        (control instanceof HTMLButtonElement || control instanceof HTMLInputElement)
        && control.type === 'submit'
    ));

    const reset = (form) => {
        form.removeAttribute('aria-busy');
        form.dataset.submitting = 'false';
        submitters(form)
            .forEach((submitter) => submitter.removeAttribute('aria-disabled'));

        const status = submitStatus(form);
        if (status) {
            status.textContent = '';
        }
    };

    forms.forEach((form) => {
        reset(form);
        form.addEventListener('submit', (event) => {
            if (form.dataset.submitting === 'true') {
                event.preventDefault();
                return;
            }

            const confirmationMessage = form.dataset.confirmMessage;
            if (confirmationMessage && !window.confirm(confirmationMessage)) {
                event.preventDefault();
                return;
            }

            form.dataset.submitting = 'true';
            form.setAttribute('aria-busy', 'true');
            submitters(form)
                .forEach((submitter) => submitter.setAttribute('aria-disabled', 'true'));

            const status = submitStatus(form);
            if (status) {
                status.textContent = status.dataset.message || '';
            }
        });
    });

    window.addEventListener('pageshow', () => forms.forEach(reset));
})();
