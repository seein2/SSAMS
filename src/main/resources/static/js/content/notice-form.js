(() => {
    const form = document.querySelector('form[data-notice-form]');
    if (!form) {
        return;
    }

    const imageEditor = form.querySelector('[data-notice-image-editor]');
    if (imageEditor && typeof DataTransfer === 'function') {
        const imageInput = imageEditor.querySelector('[data-notice-image-input]');
        const imageList = imageEditor.querySelector('[data-notice-image-order]');
        const imageError = imageEditor.querySelector('[data-notice-image-error]');
        const entries = Array.from(imageList.querySelectorAll('[data-existing-image-id]'))
            .map((item) => ({id: item.dataset.existingImageId, preview: item.querySelector('img')}));
        const maxFileBytes = 5 * 1024 * 1024;
        const maxTotalBytes = 25 * 1024 * 1024;

        const synchronizeImages = (focusIndex, focusAction) => {
            const transfer = new DataTransfer();
            entries.filter((entry) => entry.file).forEach((entry) => transfer.items.add(entry.file));
            imageInput.files = transfer.files;
            imageList.replaceChildren();
            let uploadIndex = 0;
            entries.forEach((entry, index) => {
                const item = document.createElement('li');
                item.className = 'notice-image-item';
                const order = document.createElement('input');
                order.type = 'hidden';
                order.name = 'imageOrder';
                order.value = entry.file ? `new:${uploadIndex++}` : `existing:${entry.id}`;
                const label = document.createElement('span');
                label.className = 'notice-image-label';
                const photoLabel = `${imageEditor.dataset.imageLabel} ${index + 1}`;
                entry.preview.className = 'notice-image-thumbnail';
                entry.preview.width = 80;
                entry.preview.height = 80;
                entry.preview.alt = photoLabel;
                label.textContent = entry.file
                    ? `${photoLabel} · ${imageEditor.dataset.imageNew}`
                    : photoLabel;
                const actions = document.createElement('span');
                actions.className = 'notice-image-actions';

                const addAction = (action, disabled, onClick) => {
                    const button = document.createElement('button');
                    button.type = 'button';
                    button.className = 'button secondary';
                    button.textContent = imageEditor.dataset[action];
                    button.setAttribute('aria-label', `${photoLabel} ${button.textContent}`);
                    button.dataset.imageAction = action;
                    button.disabled = disabled;
                    button.addEventListener('click', onClick);
                    actions.append(button);
                };
                const move = (destination, action) => {
                    [entries[index], entries[destination]] = [entries[destination], entries[index]];
                    synchronizeImages(destination, action);
                };
                addAction('imageUp', index === 0, () => move(index - 1, 'imageUp'));
                addAction('imageDown', index === entries.length - 1, () => move(index + 1, 'imageDown'));
                addAction('imageRemove', false, () => {
                    entries.splice(index, 1);
                    if (entry.file) {
                        URL.revokeObjectURL(entry.preview.src);
                    }
                    synchronizeImages(Math.min(index, entries.length - 1), 'imageRemove');
                    if (entries.length === 0) {
                        imageInput.focus();
                    }
                });
                item.append(order, entry.preview, label, actions);
                imageList.append(item);
            });
            if (focusIndex >= 0 && focusAction) {
                const item = imageList.children[focusIndex];
                const button = item?.querySelector(`[data-image-action="${focusAction}"]`);
                if (button && !button.disabled) {
                    button.focus();
                } else {
                    item?.querySelector('[data-image-action="imageRemove"]')?.focus();
                }
            }
        };

        imageInput.addEventListener('change', () => {
            const additions = Array.from(imageInput.files);
            const files = entries.filter((entry) => entry.file).map((entry) => entry.file).concat(additions);
            const invalid = entries.length + additions.length > 5
                || files.some((file) => file.size === 0 || file.size > maxFileBytes
                    || !['image/jpeg', 'image/png'].includes(file.type))
                || files.reduce((total, file) => total + file.size, 0) > maxTotalBytes;
            imageError.hidden = !invalid;
            imageError.textContent = invalid ? imageEditor.dataset.imageInvalid : '';
            imageInput.setAttribute('aria-invalid', String(invalid));
            if (!invalid) {
                entries.push(...additions.map((file) => {
                    const preview = document.createElement('img');
                    preview.src = URL.createObjectURL(file);
                    return {file, preview};
                }));
            }
            synchronizeImages();
        });
        synchronizeImages();
        imageEditor.querySelector('[data-notice-image-order-present]').value = 'true';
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
