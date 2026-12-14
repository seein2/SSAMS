(() => {
    const mobile = window.matchMedia('(max-width: 767px)');
    const filters = document.querySelectorAll('[data-calendar-filter]');
    const days = document.querySelectorAll('[data-calendar-day-url]');
    const closureLink = document.querySelector('[data-calendar-closure-manage-link]');
    const agenda = document.querySelector('.admin-calendar-agenda');

    function revealAgenda() {
        if (mobile.matches && agenda) agenda.scrollIntoView({block: 'nearest'});
    }

    filters.forEach(button => button.addEventListener('click', () => {
        const filter = button.dataset.calendarFilter;
        filters.forEach(item => {
            item.setAttribute('aria-pressed', String(item === button));
        });
        document.querySelectorAll('[data-calendar-entry-kind], [data-calendar-preview-kind]').forEach(item => {
            const kind = item.dataset.calendarEntryKind || item.dataset.calendarPreviewKind;
            item.hidden = filter !== 'ALL' && kind !== filter && kind !== 'CLOSURE';
        });
        revealAgenda();
    }));

    days.forEach(day => day.querySelector('.parent-calendar-day-link').addEventListener('click', event => {
        if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey
            || event.shiftKey || event.altKey || !agenda || day.classList.contains('is-outside-month')) return;
        event.preventDefault();
        days.forEach(item => item.classList.toggle('is-focused', item === day));
        if (closureLink) closureLink.href = day.dataset.calendarClosureManageUrl;
        document.querySelector('.parent-calendar-day-link[aria-current]')?.removeAttribute('aria-current');
        event.currentTarget.setAttribute('aria-current', 'date');
        agenda.querySelector('h2').textContent = day.dataset.calendarDayLabel;
        const entries = day.querySelectorAll('.admin-calendar-entry');
        agenda.querySelector('.admin-calendar-agenda-list').replaceChildren(
            ...Array.from(entries, entry => entry.cloneNode(true))
        );
        history.replaceState(null, '', day.dataset.calendarDayUrl);
        revealAgenda();
    }));
})();
