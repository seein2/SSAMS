(() => {
    const date = document.getElementById('report-date');
    const submit = () => {
        if (date.value && date.value !== date.defaultValue) date.form.requestSubmit();
    };

    date.addEventListener('change', submit);
    date.form.querySelectorAll('[data-step]').forEach(button => {
        const step = Number(button.dataset.step);
        button.hidden = false;
        button.disabled = !date.validity.valid || date.value === (step < 0 ? date.min : date.max);
        button.addEventListener('click', () => {
            date.stepUp(step);
            submit();
        });
    });
})();
