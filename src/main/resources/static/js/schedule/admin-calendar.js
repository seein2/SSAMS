(() => {
    const MOBILE_CALENDAR_QUERY = '(max-width: 680px)';
    const MAX_MOBILE_PREVIEWS = 3;
    const filterButtons = Array.from(document.querySelectorAll('[data-calendar-filter]'));
    const calendarEntries = Array.from(
        document.querySelectorAll('[data-calendar-entry-kind]')
    );
    const calendarDays = Array.from(
        document.querySelectorAll('[data-calendar-day-url]')
    );
    const fallbackEntries = Array.from(
        document.querySelectorAll('[data-calendar-fallback-kind]')
    );
    const fallbackEmptyMessages = Array.from(
        document.querySelectorAll('[data-calendar-fallback-empty]')
    );
    const eventCreateLink = document.querySelector('[data-calendar-event-create-link]');
    const closureCreateLink = document.querySelector('[data-calendar-closure-create-link]');
    const focusDate = document.querySelector('[data-calendar-focus-date]');
    const dayDialog = document.querySelector('[data-calendar-day-dialog]');
    const dialogTitle = dayDialog?.querySelector('[data-calendar-dialog-title]');
    const dialogContent = dayDialog?.querySelector('[data-calendar-dialog-content]');
    const dialogCloseButton = dayDialog?.querySelector('[data-calendar-dialog-close]');
    const mobileCalendar = window.matchMedia(MOBILE_CALENDAR_QUERY);
    const dialogSupported = Boolean(
        dayDialog && typeof dayDialog.showModal === 'function'
    );
    document.documentElement.classList.toggle(
        'calendar-dialog-supported',
        dialogSupported
    );
    let activeFilter = 'ALL';
    let selectedDay = null;
    let dialogTrigger = null;

    const isVisibleForFilter = (kind, filter) => (
        filter === 'ALL' || kind === filter || kind === 'CLOSURE'
    );

    const updateMobilePreview = (day, filter) => {
        const previews = Array.from(day.querySelectorAll('[data-calendar-preview-kind]'));
        const visiblePreviews = previews.filter((preview) => (
            isVisibleForFilter(preview.dataset.calendarPreviewKind, filter)
        ));

        previews.forEach((preview) => {
            preview.hidden = true;
        });
        visiblePreviews.slice(0, MAX_MOBILE_PREVIEWS).forEach((preview) => {
            preview.hidden = false;
        });

        const overflow = day.querySelector('[data-calendar-preview-overflow]');
        if (!overflow) {
            return;
        }
        const overflowCount = Math.max(0, visiblePreviews.length - MAX_MOBILE_PREVIEWS);
        overflow.textContent = `+${overflowCount}`;
        overflow.hidden = overflowCount === 0;
    };

    const renderDialogEntries = (day) => {
        if (!dialogContent) {
            return;
        }
        const sourceEntries = day.querySelector('.admin-calendar-day-entries');
        dialogContent.replaceChildren(
            ...(sourceEntries ? [sourceEntries.cloneNode(true)] : [])
        );
    };

    const applyFilter = (filter) => {
        activeFilter = filter;
        filterButtons.forEach((button) => {
            const active = button.dataset.calendarFilter === filter;
            button.classList.toggle('is-active', active);
            button.setAttribute('aria-pressed', String(active));
        });
        calendarEntries.forEach((entry) => {
            const kind = entry.dataset.calendarEntryKind;
            entry.hidden = !isVisibleForFilter(kind, filter);
        });
        fallbackEntries.forEach((entry) => {
            const kind = entry.dataset.calendarFallbackKind;
            entry.hidden = !isVisibleForFilter(kind, filter);
        });
        const visibleFallbackCount = fallbackEntries.filter((entry) => !entry.hidden).length;
        fallbackEmptyMessages.forEach((message) => {
            message.hidden = visibleFallbackCount > 0;
        });
        calendarDays.forEach((day) => {
            const emptyMessage = day.querySelector('[data-calendar-empty-day]');
            const visibleEntryCount = Array.from(
                day.querySelectorAll('[data-calendar-entry-kind]')
            ).filter((entry) => !entry.hidden).length;
            if (emptyMessage) {
                emptyMessage.hidden = visibleEntryCount > 0;
            }
            updateMobilePreview(day, filter);
        });
        if (dayDialog?.open && selectedDay) {
            renderDialogEntries(selectedDay);
        }
    };

    const canOpenMobileDialog = () => (
        mobileCalendar.matches
        && dialogSupported
    );

    const selectDay = (day) => {
        calendarDays.forEach((calendarDay) => {
            calendarDay.classList.toggle('is-focused', calendarDay === day);
        });
        if (eventCreateLink && day.dataset.calendarEventCreateUrl) {
            eventCreateLink.href = day.dataset.calendarEventCreateUrl;
        }
        if (closureCreateLink && day.dataset.calendarClosureCreateUrl) {
            closureCreateLink.href = day.dataset.calendarClosureCreateUrl;
        }
        if (focusDate && day.dataset.calendarFocusLabel) {
            focusDate.textContent = day.dataset.calendarFocusLabel;
        }
    };

    const openDayDialog = (day) => {
        if (!canOpenMobileDialog() || !dialogTitle || !dialogContent) {
            return false;
        }

        selectedDay = day;
        dialogTrigger = day.querySelector('.admin-calendar-day-link');
        selectDay(day);
        dialogTitle.textContent = day.dataset.calendarDayLabel || '';
        renderDialogEntries(day);

        try {
            dayDialog.showModal();
        } catch (error) {
            selectedDay = null;
            dialogTrigger = null;
            return false;
        }
        document.body.classList.add('has-calendar-dialog');
        dialogTitle.focus({preventScroll: true});
        return true;
    };

    filterButtons.forEach((button) => button.addEventListener(
        'click',
        () => applyFilter(button.dataset.calendarFilter)
    ));

    calendarDays.forEach((day) => {
        const dayLink = day.querySelector('.admin-calendar-day-link');
        dayLink?.addEventListener('click', (event) => {
            if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
                return;
            }
            if (openDayDialog(day)) {
                event.preventDefault();
            }
        });

        day.addEventListener('click', (event) => {
            if (event.defaultPrevented || event.button !== 0 || !(event.target instanceof Element)) {
                return;
            }
            if (event.target.closest('a, button, input, select, textarea, label, form')) {
                return;
            }
            if (window.getSelection()?.toString()) {
                return;
            }
            if (openDayDialog(day)) {
                return;
            }
            window.location.assign(day.dataset.calendarDayUrl);
        });
    });

    dialogCloseButton?.addEventListener('click', () => {
        dayDialog.close();
    });

    dayDialog?.addEventListener('click', (event) => {
        if (event.target !== dayDialog) {
            return;
        }
        const bounds = dayDialog.getBoundingClientRect();
        const clickedOutside = event.clientX < bounds.left
            || event.clientX > bounds.right
            || event.clientY < bounds.top
            || event.clientY > bounds.bottom;
        if (clickedOutside) {
            dayDialog.close();
        }
    });

    dayDialog?.addEventListener('close', () => {
        document.body.classList.remove('has-calendar-dialog');
        if (dialogTrigger?.isConnected) {
            dialogTrigger.focus({preventScroll: true});
        }
        dialogTrigger = null;
    });

    const closeDialogForDesktop = (event) => {
        if (!event.matches && dayDialog?.open) {
            dayDialog.close();
        }
    };
    if (typeof mobileCalendar.addEventListener === 'function') {
        mobileCalendar.addEventListener('change', closeDialogForDesktop);
    } else {
        mobileCalendar.addListener(closeDialogForDesktop);
    }

    applyFilter(activeFilter);
})();
