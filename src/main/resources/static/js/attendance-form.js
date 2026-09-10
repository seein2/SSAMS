(() => {
    const dateForm = document.querySelector('[data-attendance-date-form]');
    const dateInput = dateForm?.querySelector('input[name="date"]');
    dateInput?.addEventListener('change', () => {
        if (dateInput.value === dateInput.defaultValue || !dateForm.reportValidity()) {
            return;
        }
        dateForm.requestSubmit();
        // Keep the displayed date aligned with this register if navigation is cancelled.
        dateInput.value = dateInput.defaultValue;
    });

    const form = document.querySelector('[data-attendance-form]');
    if (!form) {
        return;
    }

    const rows = Array.from(form.querySelectorAll('[data-attendance-student]'));
    const bulkPresent = form.querySelector('[data-attendance-unrecorded-present]');
    const submit = form.querySelector('[data-attendance-submit]');
    const saveState = form.querySelector('.attendance-save-state');
    const countElements = new Map(
        Array.from(form.querySelectorAll('[data-attendance-count]'))
            .map(element => [element.dataset.attendanceCount, element])
    );
    let submitting = false;

    const selectedState = row => row.querySelector('.attendance-state-input:checked')?.value;

    const synchronize = () => {
        const counts = {PRESENT: 0, ABSENT: 0, UNRECORDED: 0};
        let dirty = false;
        rows.forEach(row => {
            const state = selectedState(row);
            if (Object.hasOwn(counts, state)) {
                counts[state] += 1;
            }
            if (state !== row.dataset.initialState) {
                dirty = true;
            }
        });

        Object.entries(counts).forEach(([state, count]) => {
            const element = countElements.get(state);
            if (element) {
                element.textContent = String(count);
            }
        });
        if (bulkPresent) {
            bulkPresent.disabled = counts.UNRECORDED === 0;
        }
        if (submit) {
            submit.disabled = !dirty;
        }
        if (saveState) {
            saveState.textContent = dirty
                ? saveState.dataset.pendingMessage
                : saveState.dataset.unchangedMessage;
        }
        form.dataset.dirty = dirty ? 'true' : 'false';
    };

    rows.forEach(row => {
        row.addEventListener('change', synchronize);
    });

    bulkPresent?.addEventListener('click', () => {
        rows.forEach(row => {
            if (selectedState(row) !== 'UNRECORDED') {
                return;
            }
            const present = row.querySelector('.attendance-state-input[value="PRESENT"]');
            if (present) {
                present.checked = true;
            }
        });
        synchronize();
    });

    form.addEventListener('submit', () => {
        submitting = true;
        if (submit) {
            submit.disabled = true;
        }
    });

    window.addEventListener('beforeunload', event => {
        if (!submitting && form.dataset.dirty === 'true') {
            event.preventDefault();
            event.returnValue = '';
        }
    });

    synchronize();
})();
