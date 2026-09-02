(() => {
    const AGENDA_HASH = '#parent-schedule-agenda';
    const dialog = document.querySelector('[data-parent-calendar-day-dialog]');
    const dialogContent = dialog?.querySelector('[data-parent-calendar-dialog-content]');
    const agenda = document.querySelector('[data-parent-calendar-agenda]');
    const dialogTitle = agenda?.querySelector('#parent-schedule-agenda-heading');
    const closeButton = agenda?.querySelector('[data-parent-calendar-dialog-close]');
    const dialogSupported = Boolean(
        dialog
        && dialogContent
        && agenda
        && typeof dialog.showModal === 'function'
    );

    if (!dialogSupported) {
        return;
    }

    dialogContent.replaceChildren(agenda);
    let dialogTrigger = null;

    const targetsDialog = () => window.location.hash === AGENDA_HASH;

    const removeDialogHash = () => {
        if (!targetsDialog()) {
            return;
        }
        window.history.replaceState(
            window.history.state,
            '',
            `${window.location.pathname}${window.location.search}`
        );
    };

    const openDialog = () => {
        if (dialog.open || !targetsDialog()) {
            return;
        }
        dialogTrigger = document.querySelector(
            '.parent-calendar-day.is-focused .parent-calendar-day-link'
        );
        try {
            dialog.showModal();
        } catch (error) {
            dialogTrigger = null;
            return;
        }
        document.body.classList.add('has-parent-calendar-dialog');
        window.requestAnimationFrame(() => {
            if (dialog.open) {
                dialogTitle?.focus({preventScroll: true});
            }
        });
    };

    closeButton?.addEventListener('click', () => {
        dialog.close();
    });

    dialog.addEventListener('cancel', (event) => {
        event.preventDefault();
        dialog.close();
    });

    dialog.addEventListener('click', (event) => {
        if (event.target !== dialog) {
            return;
        }
        const bounds = dialog.getBoundingClientRect();
        const clickedOutside = event.clientX < bounds.left
            || event.clientX > bounds.right
            || event.clientY < bounds.top
            || event.clientY > bounds.bottom;
        if (clickedOutside) {
            dialog.close();
        }
    });

    dialog.addEventListener('close', () => {
        document.body.classList.remove('has-parent-calendar-dialog');
        removeDialogHash();
        if (dialogTrigger?.isConnected) {
            dialogTrigger.focus();
        }
        dialogTrigger = null;
    });

    window.addEventListener('hashchange', () => {
        if (targetsDialog()) {
            openDialog();
        } else if (dialog.open) {
            dialog.close();
        }
    });

    openDialog();
})();
