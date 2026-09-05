(() => {
    const form = document.querySelector('form[data-notice-form]');
    if (!form) {
        return;
    }

    const audienceInputs = Array.from(form.querySelectorAll('input[name="audience"]'));
    const audiencePanels = Array.from(form.querySelectorAll('[data-notice-audience-panel]'));
    const expansionConfirmed = form.querySelector('[data-notice-expansion-confirmed]');

    const resetExpansionConfirmation = () => {
        if (expansionConfirmed) {
            expansionConfirmed.value = 'false';
        }
    };

    const selectedAudience = () => {
        const selected = audienceInputs.find((input) => input.checked);
        return selected ? selected.value : null;
    };

    const synchronizeAudiencePanel = () => {
        const audience = selectedAudience();
        audienceInputs.forEach((input) => {
            if (input.hasAttribute('aria-controls')) {
                input.setAttribute('aria-expanded', String(input.checked));
            }
        });
        audiencePanels.forEach((panel) => {
            const active = panel.dataset.noticeAudiencePanel === audience;
            panel.disabled = !active;
            panel.hidden = !active;
        });
    };

    audienceInputs.forEach((input) => input.addEventListener('change', () => {
        resetExpansionConfirmation();
        synchronizeAudiencePanel();
    }));
    synchronizeAudiencePanel();

    const selector = form.querySelector('[data-notice-target-selector]');
    const targetCheckboxes = selector
        ? Array.from(selector.querySelectorAll('[data-notice-target-checkbox]'))
        : [];
    const selectedCount = selector?.querySelector('[data-notice-selected-count]');
    const selectAll = selector?.querySelector('[data-notice-select-all]');
    const clearAll = selector?.querySelector('[data-notice-clear-all]');

    const updateSelectedCount = () => {
        if (selectedCount) {
            selectedCount.textContent = String(
                targetCheckboxes.filter((checkbox) => checkbox.checked).length
            );
        }
    };

    const targetsChanged = () => {
        resetExpansionConfirmation();
        updateSelectedCount();
    };

    targetCheckboxes.forEach((checkbox) => checkbox.addEventListener('change', targetsChanged));
    selectAll?.addEventListener('click', () => {
        targetCheckboxes.forEach((checkbox) => {
            checkbox.checked = true;
        });
        targetsChanged();
    });
    clearAll?.addEventListener('click', () => {
        targetCheckboxes.forEach((checkbox) => {
            checkbox.checked = false;
        });
        targetsChanged();
    });
    updateSelectedCount();

    const parseTargetIds = (value) => new Set(
        (value || '').split(',').map((id) => id.trim()).filter(Boolean)
    );

    const expandsAudience = () => {
        const originalAudience = form.dataset.originalAudience;
        if (!originalAudience || originalAudience === 'ALL') {
            return false;
        }
        const audience = selectedAudience();
        if (audience === 'ALL') {
            return true;
        }
        if (audience !== 'SELECTED_CHILDREN') {
            return false;
        }
        const originalTargetIds = parseTargetIds(form.dataset.originalTargetIds);
        return targetCheckboxes.some(
            (checkbox) => checkbox.checked && !originalTargetIds.has(checkbox.value)
        );
    };

    if (form.hasAttribute('data-notice-edit-form')) {
        resetExpansionConfirmation();
        form.addEventListener('submit', (event) => {
            if (!expandsAudience()) {
                resetExpansionConfirmation();
                return;
            }
            const message = form.dataset.expansionConfirmMessage;
            if (!message || !window.confirm(message)) {
                event.preventDefault();
                event.stopImmediatePropagation();
                resetExpansionConfirmation();
                return;
            }
            if (expansionConfirmed) {
                expansionConfirmed.value = 'true';
            }
        });
    }

    window.addEventListener('pageshow', () => {
        resetExpansionConfirmation();
        synchronizeAudiencePanel();
        updateSelectedCount();
    });
})();
