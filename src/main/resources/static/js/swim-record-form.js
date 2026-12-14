(() => {
    let batch = document.querySelector('[data-record-batch]');
    const edit = document.querySelector('form[data-record-edit]');
    let form = batch || edit;
    if (!form) return;

    const formContainer = batch ? batch.parentElement : form;
    let rows = batch ? Array.from(batch.querySelectorAll('[data-record-row]')) : [];
    const editInputs = edit ? Array.from(edit.querySelectorAll('input:not([type="hidden"]), select')) : [];
    const editInitial = editInputs.map(input => input.value);
    let rowActionButtons = batch ? Array.from(batch.querySelectorAll('[data-record-edit], [data-record-delete]')) : [];
    const filterForm = document.querySelector('[data-record-filters]');
    const filterInputs = filterForm ? Array.from(filterForm.querySelectorAll('input[name], select[name]')) : [];
    const loadError = document.querySelector('[data-record-load-error]');
    const studentSearch = document.querySelector('[data-record-student-search]');
    const studentSearchInput = studentSearch?.querySelector('input');
    const studentSearchCount = studentSearch?.querySelector('[data-record-student-count]');
    let appliedFilters = filterInputs.map(input => input.value);
    let loading = false;
    let latestRequest = 0;
    let dirty = false;
    let submitting = false;
    let inlineRow = null;
    let lockedTime = null;
    let lockedTimeWasDisabled = false;

    const synchronize = () => {
        if (!batch) {
            dirty = form.dataset.submitFailed === 'true'
                || editInputs.some((input, index) => input.value !== editInitial[index]);
            return;
        }
        let changed = 0;
        rows.forEach(row => {
            const modified = row.querySelector('[data-record-time]').value !== (row.dataset.initialTime || '');
            row.classList.toggle('is-changed', modified);
            if (modified) changed++;
        });
        dirty = changed > 0 || form.dataset.submitFailed === 'true';
        const count = form.querySelector('[data-changed-count]');
        if (count) count.textContent = count.dataset.changedCount.replace('{0}', String(changed));
        updateSaveButton();
    };

    const filterStudents = () => {
        if (!studentSearch) return;
        const query = studentSearchInput.value.trim().toLowerCase();
        let matches = 0;
        rows.forEach(row => {
            row.hidden = !row.querySelector('legend').textContent.toLowerCase().includes(query);
            if (!row.hidden) matches++;
        });
        studentSearch.hidden = rows.length === 0;
        studentSearchCount.textContent = studentSearchCount.dataset.countMessage
            .replace('{0}', String(matches)).replace('{1}', String(rows.length))
            + (matches === 0 ? ` ${studentSearchCount.dataset.emptyMessage}` : '');
    };

    const hasRecord = row => {
        const recordId = row.querySelector('[data-record-id]');
        const version = row.querySelector('[data-record-version]');
        return Boolean(recordId?.value && version?.value);
    };

    const updateSaveButton = () => {
        const save = batch?.querySelector('[data-record-submit]');
        if (save) save.disabled = !dirty || inlineRow !== null || loading || submitting;
    };

    const updateControls = () => {
        const pending = inlineRow !== null;
        form.inert = loading;
        if (pending || submitting || loading) form.setAttribute('aria-busy', 'true');
        else form.removeAttribute('aria-busy');
        rows.forEach(row => {
            const actions = row.querySelector('[data-record-actions]');
            if (actions) actions.hidden = !hasRecord(row);
        });
        rowActionButtons.forEach(button => {
            button.disabled = pending || submitting || loading;
        });
        form.querySelectorAll('button[type="submit"]').forEach(button => {
            button.disabled = pending || loading;
            if (pending || submitting || loading) button.setAttribute('aria-disabled', 'true');
            else button.removeAttribute('aria-disabled');
        });
        updateSaveButton();
        filterInputs.forEach(input => {
            input.disabled = pending || submitting;
        });
        if (studentSearchInput) studentSearchInput.disabled = pending || submitting;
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
        if (!batch || inlineRow || submitting || loading) return;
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

    const restoreFilters = () => {
        filterInputs.forEach((input, index) => { input.value = appliedFilters[index]; });
    };

    const reloadRegister = async () => {
        if (inlineRow || submitting) {
            restoreFilters();
            return;
        }
        const request = ++latestRequest;
        const values = filterInputs.map(input => input.value);
        if (!filterForm.checkValidity() || values.every((value, index) => value === appliedFilters[index])) {
            restoreFilters();
            loading = false;
            updateControls();
            return;
        }
        synchronize();
        if (dirty && !loading && !window.confirm(form.dataset.unsavedMessage)) {
            restoreFilters();
            return;
        }
        loading = true;
        loadError.hidden = true;
        updateControls();
        try {
            const url = new URL(filterForm.action, window.location.href);
            filterInputs.forEach((input, index) => url.searchParams.set(input.name, values[index]));
            url.searchParams.set('fragment', 'true');
            const response = await fetch(url, {headers: {'Accept': 'text/html'}, cache: 'no-store'});
            if (!response.ok || response.redirected) throw new Error('Record lookup failed');
            const page = new DOMParser().parseFromString(await response.text(), 'text/html');
            if (request !== latestRequest) return;
            const nextForm = page.querySelector('form[data-record-batch]');
            if (!nextForm || filterInputs.some((input, index) => nextForm.elements.namedItem(input.name)?.value !== values[index])) {
                throw new Error('Unexpected record form');
            }
            form.replaceWith(nextForm);
            batch = form = nextForm;
            rows = Array.from(batch.querySelectorAll('[data-record-row]'));
            rowActionButtons = Array.from(batch.querySelectorAll('[data-record-edit], [data-record-delete]'));
            filterStudents();
            appliedFilters = values;
            url.searchParams.delete('fragment');
            document.querySelectorAll('.language-switcher input[name="returnTo"]').forEach(input => {
                input.value = url.pathname + url.search;
            });
        } catch {
            if (request !== latestRequest) return;
            restoreFilters();
            loadError.hidden = false;
        } finally {
            if (request === latestRequest) {
                loading = false;
                updateControls();
                synchronize();
            }
        }
    };

    formContainer.addEventListener('focusin', event => {
        if (!batch || !event.target.matches('[data-record-time]')) return;
        const bar = batch.querySelector('.swim-save-bar');
        if (bar && event.target.getBoundingClientRect().bottom > bar.getBoundingClientRect().top) {
            event.target.scrollIntoView({block: 'center'});
        }
    });
    formContainer.addEventListener('keydown', event => {
        if (!batch || event.key !== 'Enter' || event.isComposing || !event.target.matches('[data-record-time]')) return;
        event.preventDefault();
        const current = event.target.closest('[data-record-row]');
        const next = rows.slice(rows.indexOf(current) + 1)
            .find(row => !row.hidden && row.querySelector('[data-record-time]:enabled'));
        next?.querySelector('[data-record-time]').focus();
    });
    formContainer.addEventListener('input', synchronize);
    formContainer.addEventListener('change', synchronize);
    formContainer.addEventListener('submit', event => {
        if (event.defaultPrevented) return;
        if (inlineRow || submitting || loading) {
            event.preventDefault();
            return;
        }
        submitting = true;
        updateControls();
    });
    formContainer.addEventListener('click', event => {
        const button = event.target.closest('button[data-record-edit], button[data-record-delete]');
        if (button) submitInline(button, button.hasAttribute('data-record-delete') ? 'delete' : 'edit');
    });
    filterForm?.addEventListener('change', reloadRegister);
    filterForm?.addEventListener('submit', event => {
        event.preventDefault();
        reloadRegister();
    });
    studentSearchInput?.addEventListener('input', filterStudents);
    window.addEventListener('beforeunload', event => {
        if ((dirty || inlineRow) && !submitting) {
            event.preventDefault();
            event.returnValue = '';
        }
    });
    window.addEventListener('pageshow', () => {
        latestRequest++;
        loading = false;
        restoreFilters();
        if (inlineRow) finishInline(inlineRow);
        submitting = false;
        updateControls();
        filterStudents();
        synchronize();
    });
    updateControls();
    filterStudents();
    synchronize();
})();
