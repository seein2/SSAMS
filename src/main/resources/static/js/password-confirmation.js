(() => {
    const loginId = document.getElementById('loginId');
    const password = document.getElementById('password');
    const confirmation = document.getElementById('passwordConfirmation');
    const status = document.getElementById('passwordMatchStatus');

    if (!password || !confirmation || !status) {
        return;
    }

    const serverLoginIdError = document.getElementById('loginIdError');
    const serverPasswordError = document.getElementById('passwordError');
    const serverConfirmationError = document.getElementById('passwordConfirmationError');
    const loginIdHelp = document.getElementById('loginIdHelp');
    const passwordHelp = document.getElementById('passwordHelp');
    const encoder = new TextEncoder();

    const dismissServerError = (input, error, help) => {
        if (error) {
            error.hidden = true;
        }

        input.removeAttribute('aria-invalid');
        if (help) {
            help.hidden = false;
            input.setAttribute('aria-describedby', help.id);
        } else {
            input.removeAttribute('aria-describedby');
        }
    };

    const synchronizeStatus = () => {
        status.classList.remove('field-help', 'field-error', 'field-success');
        status.textContent = '';

        if (serverConfirmationError && !serverConfirmationError.hidden) {
            confirmation.setAttribute('aria-invalid', 'true');
            confirmation.setAttribute('aria-describedby', serverConfirmationError.id);
            return;
        }

        confirmation.removeAttribute('aria-invalid');
        confirmation.removeAttribute('aria-describedby');
        if (confirmation.value.length === 0) {
            return;
        }

        const matches = password.value === confirmation.value;
        const passwordLengthValid = Array.from(password.value).length >= password.minLength
            && password.value.length <= password.maxLength
            && encoder.encode(password.value).length <= Number(password.dataset.maxBytes);
        if (matches && (!passwordLengthValid || password.value.trim().length === 0
                || (serverPasswordError && !serverPasswordError.hidden))) {
            return;
        }

        status.textContent = matches
            ? status.dataset.matchMessage
            : status.dataset.mismatchMessage;
        status.classList.add(matches ? 'field-success' : 'field-error');
        confirmation.setAttribute('aria-describedby', status.id);
        if (!matches) {
            confirmation.setAttribute('aria-invalid', 'true');
        }
    };

    loginId?.addEventListener('input', () => {
        dismissServerError(loginId, serverLoginIdError, loginIdHelp);
    });

    const currentPassword = document.getElementById('currentPassword');
    const currentPasswordError = document.getElementById('currentPasswordError');
    currentPassword?.addEventListener('input', () => {
        dismissServerError(currentPassword, currentPasswordError);
    });

    const handlePasswordInput = () => {
        dismissServerError(password, serverPasswordError, passwordHelp);
        synchronizeStatus();
    };

    const handleConfirmationInput = () => {
        dismissServerError(confirmation, serverConfirmationError);
        synchronizeStatus();
    };

    password.addEventListener('input', handlePasswordInput);
    confirmation.addEventListener('input', handleConfirmationInput);
    synchronizeStatus();
})();
