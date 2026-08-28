(() => {
    const password = document.getElementById('password');
    const confirmation = document.getElementById('passwordConfirmation');
    const status = document.getElementById('passwordMatchStatus');

    if (!password || !confirmation || !status) {
        return;
    }

    const dismissStaleServerMismatch = () => {
        const serverMismatch = document.getElementById('passwordConfirmationMatchingError');

        if (!serverMismatch) {
            return;
        }

        serverMismatch.hidden = true;
        const describedBy = (confirmation.getAttribute('aria-describedby') || '')
            .split(/\s+/)
            .filter((id) => id && id !== serverMismatch.id);
        confirmation.setAttribute('aria-describedby', describedBy.join(' '));

        if (!document.getElementById('passwordConfirmationError')) {
            confirmation.removeAttribute('aria-invalid');
        }
    };

    const synchronizeStatus = () => {
        status.classList.remove('field-help', 'field-error', 'field-success');

        if (confirmation.value.length === 0) {
            status.textContent = '';
            return;
        }

        const matches = password.value === confirmation.value;
        status.textContent = matches
            ? status.dataset.matchMessage
            : status.dataset.mismatchMessage;
        status.classList.add(matches ? 'field-success' : 'field-error');
    };

    const handleInput = () => {
        dismissStaleServerMismatch();
        synchronizeStatus();
    };

    password.addEventListener('input', handleInput);
    confirmation.addEventListener('input', handleInput);
    synchronizeStatus();
})();
