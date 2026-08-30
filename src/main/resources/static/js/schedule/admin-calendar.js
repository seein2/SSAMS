(() => {
    const filterButtons = Array.from(document.querySelectorAll('[data-calendar-filter]'));
    const calendarEntries = Array.from(
        document.querySelectorAll('[data-calendar-entry-kind]')
    );
    const calendarDays = Array.from(
        document.querySelectorAll('[data-calendar-day-url]')
    );

    const applyFilter = (filter) => {
        filterButtons.forEach((button) => {
            const active = button.dataset.calendarFilter === filter;
            button.classList.toggle('is-active', active);
            button.setAttribute('aria-pressed', String(active));
        });
        calendarEntries.forEach((entry) => {
            const kind = entry.dataset.calendarEntryKind;
            entry.hidden = filter !== 'ALL' && kind !== filter && kind !== 'CLOSURE';
        });
        calendarDays.forEach((day) => {
            const emptyMessage = day.querySelector('[data-calendar-empty-day]');
            if (!emptyMessage) {
                return;
            }
            const hasVisibleEntry = Array.from(
                day.querySelectorAll('[data-calendar-entry-kind]')
            ).some((entry) => !entry.hidden);
            emptyMessage.hidden = hasVisibleEntry;
        });
    };

    filterButtons.forEach((button) => button.addEventListener(
        'click',
        () => applyFilter(button.dataset.calendarFilter)
    ));

    calendarDays.forEach((day) => day.addEventListener('click', (event) => {
        if (event.defaultPrevented || event.button !== 0 || !(event.target instanceof Element)) {
            return;
        }
        if (event.target.closest('a, button, input, select, textarea, label, form')) {
            return;
        }
        if (window.getSelection()?.toString()) {
            return;
        }
        window.location.assign(day.dataset.calendarDayUrl);
    }));
})();
