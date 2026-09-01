(() => {
    const synchronizePanels = (inputName, panelAttribute) => {
        const selected = document.querySelector(`input[name="${inputName}"]:checked`);
        const selectedValue = selected ? selected.value : null;

        document.querySelectorAll(`input[name="${inputName}"]`).forEach((input) => {
            if (input.hasAttribute('aria-controls')) {
                input.setAttribute('aria-expanded', String(input === selected));
            }
        });

        document.querySelectorAll(`[${panelAttribute}]`).forEach((panel) => {
            const active = panel.getAttribute(panelAttribute) === selectedValue;
            panel.disabled = !active;
            panel.hidden = !active;
        });
    };

    const bindPanels = (inputName, panelAttribute) => {
        const inputs = document.querySelectorAll(`input[name="${inputName}"]`);
        inputs.forEach((input) => input.addEventListener(
            'change',
            () => synchronizePanels(inputName, panelAttribute)
        ));
        synchronizePanels(inputName, panelAttribute);
    };

    bindPanels('targetScope', 'data-target-scope-panel');

    const eventDate = document.querySelector('input[name="eventDate"]');
    const closureConfirmationPanel = document.querySelector(
        '[data-closure-confirmation-panel]'
    );
    if (eventDate && closureConfirmationPanel) {
        const clearStaleClosureConfirmation = () => {
            const matchesClosureDate = (
                eventDate.value === closureConfirmationPanel.dataset.closureDate
            );
            closureConfirmationPanel.disabled = !matchesClosureDate;
            closureConfirmationPanel.hidden = !matchesClosureDate;
            if (matchesClosureDate) {
                return;
            }
            const confirmation = closureConfirmationPanel.querySelector(
                '[data-closure-confirmed]'
            );
            const confirmedDate = closureConfirmationPanel.querySelector(
                '[data-closure-confirmed-date]'
            );
            if (confirmation) {
                confirmation.checked = false;
            }
            if (confirmedDate) {
                confirmedDate.value = '';
            }
        };
        eventDate.addEventListener('change', clearStaleClosureConfirmation);
        clearStaleClosureConfirmation();
    }

    document.querySelectorAll('[data-event-target-selector]').forEach((selector) => {
        const checkboxes = Array.from(
            selector.querySelectorAll('[data-target-checkbox]')
        );
        const selectedCount = selector.querySelector('[data-selected-target-count]');
        const selectAll = selector.querySelector('[data-select-all-targets]');
        const clearAll = selector.querySelector('[data-clear-targets]');

        const updateSelectedCount = () => {
            if (!selectedCount) {
                return;
            }
            selectedCount.textContent = checkboxes.filter((checkbox) => checkbox.checked).length;
        };

        checkboxes.forEach((checkbox) => checkbox.addEventListener(
            'change',
            updateSelectedCount
        ));
        selectAll?.addEventListener('click', () => {
            checkboxes.forEach((checkbox) => {
                checkbox.checked = true;
            });
            updateSelectedCount();
        });
        clearAll?.addEventListener('click', () => {
            checkboxes.forEach((checkbox) => {
                checkbox.checked = false;
            });
            updateSelectedCount();
        });
        updateSelectedCount();
    });
})();
