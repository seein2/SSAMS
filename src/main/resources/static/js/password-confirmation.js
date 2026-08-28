(() => {
    const password = document.getElementById('password');
    const confirmation = document.getElementById('passwordConfirmation');
    const status = document.getElementById('passwordMatchStatus');

    if (!password || !confirmation || !status) {
        return;
    }

    const serverMismatch = document.getElementById('passwordConfirmationMatchingError');
    const serverConfirmationError = document.getElementById('passwordConfirmationError');

    const dismissServerError = (error) => {
        if (!error || error.hidden) {
            return;
        }

        error.hidden = true;
        const describedBy = (confirmation.getAttribute('aria-describedby') || '')
            .split(/\s+/)
            .filter((id) => id && id !== error.id);
        confirmation.setAttribute('aria-describedby', describedBy.join(' '));
    };

    const synchronizeInvalidState = () => {
        const hasVisibleServerError = [serverMismatch, serverConfirmationError]
            .some((error) => error && !error.hidden);
        const hasClientMismatch = confirmation.value.length > 0
            && password.value !== confirmation.value;

        if (hasVisibleServerError || hasClientMismatch) {
            confirmation.setAttribute('aria-invalid', 'true');
            return;
        }

        confirmation.removeAttribute('aria-invalid');
    };

    const synchronizeStatus = () => {
        status.classList.remove('field-help', 'field-error', 'field-success');

        if (confirmation.value.length === 0) {
            status.textContent = '';
            synchronizeInvalidState();
            return;
        }

        const matches = password.value === confirmation.value;
        status.textContent = matches
            ? status.dataset.matchMessage
            : status.dataset.mismatchMessage;
        status.classList.add(matches ? 'field-success' : 'field-error');
        synchronizeInvalidState();
    };

    const handlePasswordInput = () => {
        dismissServerError(serverMismatch);
        synchronizeStatus();
    };

    const handleConfirmationInput = () => {
        dismissServerError(serverMismatch);
        dismissServerError(serverConfirmationError);
        synchronizeStatus();
    };

    password.addEventListener('input', handlePasswordInput);
    confirmation.addEventListener('input', handleConfirmationInput);
    synchronizeStatus();
})();
