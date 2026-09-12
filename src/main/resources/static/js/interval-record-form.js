(() => {
    const form = document.querySelector('[data-interval-form]');
    if (!form) return;

    const inputs = Array.from(form.querySelectorAll('input:not([type="hidden"]), select'));
    const valueOf = input => input.type === 'checkbox' ? input.checked : input.value;
    const initial = inputs.map(valueOf);
    let dirty = false;
    const synchronize = () => {
        dirty = form.dataset.submitFailed === 'true'
            || inputs.some((input, index) => valueOf(input) !== initial[index]);
    };
    form.addEventListener('input', synchronize);
    form.addEventListener('change', synchronize);
    window.addEventListener('beforeunload', event => {
        if (dirty && form.dataset.submitting !== 'true') {
            event.preventDefault();
            event.returnValue = '';
        }
    });
    window.addEventListener('pageshow', synchronize);
    form.querySelector('[role="alert"][tabindex="-1"]')?.focus();
    synchronize();

    const date = form.querySelector('[name="performedOn"]');
    const studentList = form.querySelector('.interval-student-list');
    if (!date || !studentList || !form.dataset.studentsUrl) return;

    let latestRequest = 0;
    date.addEventListener('change', async () => {
        const request = ++latestRequest;
        const performedOn = date.value;
        if (!performedOn || !date.validity.valid) return;

        try {
            const url = new URL(form.dataset.studentsUrl, window.location.href);
            url.searchParams.set('performedOn', performedOn);
            const response = await fetch(url, {headers: {'Accept': 'application/json'}, cache: 'no-store'});
            if (!response.ok) return;
            const ids = await response.json();
            if (request !== latestRequest || date.value !== performedOn || !Array.isArray(ids)) return;

            const students = new Map(Array.from(studentList.querySelectorAll('.interval-student'))
                .map(student => [student.querySelector('[name="childIds"]').value, student]));
            const ordered = ids.map(id => students.get(id)).filter(Boolean);
            ordered.forEach(student => students.delete(student.querySelector('[name="childIds"]').value));
            studentList.append(...ordered, ...students.values());
        } catch {
            // Keep the current list and selections when the date lookup fails.
        }
    });
})();
