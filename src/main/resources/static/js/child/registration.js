(() => {
    const modeInputs = document.querySelectorAll('input[name="parentMode"]');
    const panels = document.querySelectorAll('[data-parent-mode-panel]');
    const existingParent = document.getElementById('existingParentId');
    const newParentName = document.getElementById('newParentName');

    const synchronizePanels = () => {
        const selected = document.querySelector('input[name="parentMode"]:checked');
        const selectedMode = selected ? selected.value : null;

        modeInputs.forEach((input) => {
            if (input.hasAttribute('aria-controls')) {
                input.setAttribute('aria-expanded', String(input === selected));
            }
        });

        panels.forEach((panel) => {
            const active = panel.dataset.parentModePanel === selectedMode;
            panel.disabled = !active;
            panel.hidden = !active;
        });

        if (existingParent) {
            const required = selectedMode === 'EXISTING';
            existingParent.required = required;
            existingParent.setAttribute('aria-required', String(required));
        }
        if (newParentName) {
            const required = selectedMode === 'NEW';
            newParentName.required = required;
            newParentName.setAttribute('aria-required', String(required));
        }
    };

    modeInputs.forEach((input) => input.addEventListener('change', synchronizePanels));
    synchronizePanels();
})();
