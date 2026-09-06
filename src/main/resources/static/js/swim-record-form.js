(() => {
    const batch = document.querySelector('[data-record-batch]');
    const edit = document.querySelector('form[data-record-edit]');
    const form = batch || edit;
    if (!form) return;

    const rows = batch ? Array.from(batch.querySelectorAll('[data-record-row]')) : [];
    const editInputs = edit ? Array.from(edit.querySelectorAll('input:not([type="hidden"]), select')) : [];
    const editInitial = editInputs.map(input => input.value);
    const rowActionButtons = batch ? Array.from(batch.querySelectorAll('[data-record-edit], [data-record-delete]')) : [];
    const filterForm = document.querySelector('[data-record-filters]');
    const filterSubmitButtons = filterForm ? Array.from(filterForm.querySelectorAll('button[type="submit"], input[type="submit"]')) : [];
    let dirty = false;
    let submitting = false;
    let inlineRow = null;
    let lockedTime = null;
    let lockedTimeWasDisabled = false;

    const synchronize = () => {
        dirty = form.dataset.submitFailed === 'true' || (batch
            ? rows.some(row => row.querySelector('[data-record-time]').value !== (row.dataset.initialTime || ''))
            : editInputs.some((input, index) => input.value !== editInitial[index]));
    };

    const hasRecord = row => {
        const recordId = row.querySelector('[data-record-id]');
        const version = row.querySelector('[data-record-version]');
        return Boolean(recordId?.value && version?.value);
    };

    const updateControls = () => {
        const pending = inlineRow !== null;
        if (pending || submitting) form.setAttribute('aria-busy', 'true');
        else form.removeAttribute('aria-busy');
        rows.forEach(row => {
            const actions = row.querySelector('[data-record-actions]');
            if (actions) actions.hidden = !hasRecord(row);
        });
        rowActionButtons.forEach(button => {
            button.disabled = pending || submitting;
        });
        form.querySelectorAll('button[type="submit"]').forEach(button => {
            button.disabled = pending;
            if (pending || submitting) button.setAttribute('aria-disabled', 'true');
            else button.removeAttribute('aria-disabled');
        });
        filterSubmitButtons.forEach(button => {
            button.disabled = pending || submitting;
            if (pending || submitting) button.setAttribute('aria-disabled', 'true');
            else button.removeAttribute('aria-disabled');
        });
    };

    const showFeedback = (row, message, state) => {
        const feedback = row.querySelector('[data-record-feedback]');
        if (!feedback) return;
        feedback.classList.toggle('is-success', state === 'success');
        feedback.classList.toggle('is-error', state === 'error');
        feedback.setAttribute('role', state === 'error' ? 'alert' : 'status');
        feedback.setAttribute('aria-live', state === 'error' ? 'assertive' : 'polite');
        feedback.textContent = message;
        feedback.hidden = false;
    };

    const updatePersonalBest = (row, value) => {
        const metadata = row.querySelector('[data-record-meta]');
        const personalBest = row.querySelector('[data-record-pb]');
        if (!metadata || !personalBest) return;
        personalBest.textContent = value === '' ? '' : `${form.dataset.personalBestPrefix} ${value}`;
        personalBest.hidden = value === '';
        metadata.hidden = !row.querySelector('[data-record-inactive]') && personalBest.hidden;
    };

    const clearRowError = (row, time) => {
        const error = row.querySelector('[data-record-field-error]');
        if (error) {
            error.textContent = '';
            error.hidden = true;
        }
        time.removeAttribute('aria-invalid');
        if (error && time.getAttribute('aria-describedby') === error.id) {
            time.removeAttribute('aria-describedby');
        }
        const remainingRowErrors = rows.some(item => {
            const fieldError = item.querySelector('[data-record-field-error]');
            return fieldError && !fieldError.hidden;
        });
        if (!remainingRowErrors && !form.querySelector('[data-record-common-error]')) {
            const summary = form.querySelector('[data-record-error-summary]');
            if (summary) summary.hidden = true;
            form.dataset.submitFailed = 'false';
        }
    };

    const validSuccess = (payload, action) => {
        if (!payload || typeof payload.message !== 'string' || payload.message.trim() === ''
                || typeof payload.personalBest !== 'string') {
            return false;
        }
        if (action === 'edit') {
            return typeof payload.time === 'string' && Number.isSafeInteger(payload.version) && payload.version >= 0;
        }
        return payload.time === '' && payload.version === null;
    };

    const validError = payload => payload && typeof payload.message === 'string' && payload.message.trim() !== ''
        && payload.time === null && payload.version === null && payload.personalBest === null;

    const finishInline = row => {
        if (lockedTime) {
            lockedTime.disabled = hasRecord(row) ? lockedTimeWasDisabled : Boolean(row.querySelector('[data-record-inactive]'));
        }
        lockedTime = null;
        lockedTimeWasDisabled = false;
        row.removeAttribute('aria-busy');
        inlineRow = null;
        updateControls();
        synchronize();
    };

    const submitInline = async (button, action) => {
        if (!batch || inlineRow || submitting) return;
        const row = button.closest('[data-record-row]');
        if (!row || !hasRecord(row)) return;
        if (action === 'delete') {
            if (!button.dataset.confirmMessage) {
                showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
                return;
            }
            if (!window.confirm(button.dataset.confirmMessage)) return;
        }

        const childId = row.querySelector('[data-record-child-id]');
        const recordId = row.querySelector('[data-record-id]');
        const version = row.querySelector('[data-record-version]');
        const time = row.querySelector('[data-record-time]');
        const csrf = form.querySelector('input[name="_csrf"]');
        const actionUrl = button.dataset.actionUrl;
        const measuredOn = form.querySelector('#batchMeasuredOn');
        const stroke = form.querySelector('#batchStroke');
        const distance = form.querySelector('#batchDistanceM');
        const missingEditFields = action === 'edit' && (!measuredOn || !stroke || !distance);
        if (!childId?.value || !recordId?.value || !version?.value || !time || !csrf?.value || !actionUrl
                || missingEditFields) {
            showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
            return;
        }

        const body = new URLSearchParams();
        body.set('childId', childId.value);
        body.set('expectedVersion', version.value);
        body.set(csrf.name, csrf.value);
        if (action === 'edit') {
            body.set('measuredOn', measuredOn.value);
            body.set('stroke', stroke.value);
            body.set('distanceM', distance.value);
            body.set('time', time.value);
        }

        inlineRow = row;
        lockedTime = time;
        lockedTimeWasDisabled = time.disabled;
        time.disabled = true;
        row.setAttribute('aria-busy', 'true');
        showFeedback(row, form.dataset.inlineProcessingMessage, 'processing');
        updateControls();

        try {
            const response = await fetch(actionUrl, {
                method: 'POST',
                credentials: 'same-origin',
                headers: {
                    'Accept': 'application/json',
                    'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'
                },
                body: body.toString()
            });
            const contentType = response.headers.get('content-type') || '';
            if (!contentType.toLowerCase().includes('application/json')) {
                showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
                return;
            }

            let payload;
            try {
                payload = await response.json();
            } catch (error) {
                showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
                return;
            }
            if (!response.ok) {
                showFeedback(row, validError(payload) ? payload.message : form.dataset.inlineUnavailableMessage, 'error');
                return;
            }
            if (!validSuccess(payload, action)) {
                showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
                return;
            }

            time.value = payload.time;
            row.dataset.initialTime = payload.time;
            version.value = payload.version === null ? '' : String(payload.version);
            updatePersonalBest(row, payload.personalBest);
            clearRowError(row, time);
            if (action === 'delete') {
                recordId.value = '';
                row.querySelector('[data-record-actions]')?.setAttribute('hidden', '');
            }
            showFeedback(row, payload.message, 'success');
        } catch (error) {
            showFeedback(row, form.dataset.inlineUnavailableMessage, 'error');
        } finally {
            finishInline(row);
        }
    };

    form.addEventListener('input', synchronize);
    form.addEventListener('change', synchronize);
    form.addEventListener('submit', event => {
        if (event.defaultPrevented) return;
        if (inlineRow || submitting) {
            event.preventDefault();
            return;
        }
        submitting = true;
        updateControls();
    });
    rowActionButtons.forEach(button => {
        button.addEventListener('click', () => submitInline(button, button.hasAttribute('data-record-delete') ? 'delete' : 'edit'));
    });
    filterForm?.addEventListener('submit', event => {
        if (inlineRow) {
            event.preventDefault();
            return;
        }
        if (dirty && !window.confirm(form.dataset.unsavedMessage)) {
            event.preventDefault();
            return;
        }
        submitting = true;
        updateControls();
    });
    window.addEventListener('beforeunload', event => {
        if ((dirty || inlineRow) && !submitting) {
            event.preventDefault();
            event.returnValue = '';
        }
    });
    window.addEventListener('pageshow', () => {
        if (inlineRow) finishInline(inlineRow);
        submitting = false;
        updateControls();
        synchronize();
    });
    updateControls();
    synchronize();
})();
