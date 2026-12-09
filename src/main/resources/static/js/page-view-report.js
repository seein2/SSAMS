(() => {
    const dateInput = document.getElementById('report-date');
    dateInput?.addEventListener('change', () => {
        if (dateInput.value && dateInput.value !== dateInput.defaultValue) {
            dateInput.form.requestSubmit();
        }
    });
})();
