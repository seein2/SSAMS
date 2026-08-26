(() => {
    const modeInputs = document.querySelectorAll('input[name="parentMode"]');
    const panels = document.querySelectorAll('[data-parent-mode-panel]');

    const synchronizePanels = () => {
        const selected = document.querySelector('input[name="parentMode"]:checked');
        const selectedMode = selected ? selected.value : null;

        panels.forEach((panel) => {
            const active = panel.dataset.parentModePanel === selectedMode;
            panel.disabled = !active;
            panel.classList.toggle('is-disabled', !active);
        });
    };

    modeInputs.forEach((input) => input.addEventListener('change', synchronizePanels));
    synchronizePanels();
})();
