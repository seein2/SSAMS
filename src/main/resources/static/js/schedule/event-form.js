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

    const eventDates = document.querySelector('[data-event-dates], [data-closure-dates]');
    if (eventDates) {
        const selectedCount = document.querySelector('[data-selected-date-count]');
        const selectedList = document.querySelector('[data-selected-date-list]');
        const status = document.querySelector('[data-date-selection-status]');
        const focusStatus = document.querySelector('[data-date-focus-status]');
        const closurePanels = document.querySelectorAll('[data-closure-confirmation-panel]');
        const formatDate = (date) => [
            date.getFullYear(),
            String(date.getMonth() + 1).padStart(2, '0'),
            String(date.getDate()).padStart(2, '0')
        ].join('-');
        const parseDates = (value) => {
            if (!value.trim()) {
                return [];
            }
            const dates = value.split(',').map((part) => part.trim());
            if (dates.some((date) => !/^[1-9]\d{3}-\d{2}-\d{2}$/.test(date))) {
                return null;
            }
            const uniqueDates = [...new Set(dates)].sort();
            const parsed = uniqueDates.map((date) => {
                const [year, month, day] = date.split('-').map(Number);
                return new Date(year, month - 1, day);
            });
            return parsed.every((date, index) => formatDate(date) === uniqueDates[index])
                ? parsed : null;
        };
        const updateDates = () => {
            const dates = parseDates(eventDates.value);
            const values = dates ? dates.map(formatDate) : [];
            selectedCount.textContent = values.length;
            selectedList.replaceChildren(...values.map((value) => {
                const item = document.createElement('li');
                item.textContent = value;
                return item;
            }));
            status.textContent = dates === null ? eventDates.dataset.invalidMessage
                : values.length > 100 ? eventDates.dataset.limitMessage : '';
            closurePanels.forEach((panel) => {
                const matches = values.includes(panel.dataset.closureDate);
                panel.hidden = !matches;
                panel.disabled = !matches;
                if (!matches) {
                    panel.querySelector('[data-closure-confirmed]').checked = false;
                }
            });
        };
        updateDates();

        if (typeof AirDatepicker !== 'undefined') {
            let rawInput = eventDates.value;
            const initialDates = parseDates(rawInput);
            const picker = new AirDatepicker(eventDates, {
                classes: 'event-date-picker',
                // Air Datepicker 3.5.3 한국어 설정. 라이선스: /js/vendor/air-datepicker-3.5.3/LICENSE.md
                locale: {
                    days: ['일요일', '월요일', '화요일', '수요일', '목요일', '금요일', '토요일'],
                    daysShort: ['일', '월', '화', '수', '목', '금', '토'],
                    daysMin: ['일', '월', '화', '수', '목', '금', '토'],
                    months: ['1월', '2월', '3월', '4월', '5월', '6월', '7월', '8월', '9월', '10월', '11월', '12월'],
                    monthsShort: ['1월', '2월', '3월', '4월', '5월', '6월', '7월', '8월', '9월', '10월', '11월', '12월'],
                    today: '오늘',
                    clear: '초기화',
                    dateFormat: 'MM/dd/yyyy',
                    timeFormat: 'hh:mm aa',
                    firstDay: 0
                },
                dateFormat: () => rawInput,
                multipleDates: 100,
                selectedDates: initialDates?.slice(0, 100),
                startDate: initialDates?.[0] || new Date(),
                minDate: new Date(1000, 0, 1),
                maxDate: new Date(9999, 11, 31),
                moveToOtherMonthsOnSelect: false,
                showEvent: 'click',
                buttons: [
                    {
                        content: eventDates.dataset.clearLabel,
                        attrs: {type: 'button'},
                        onClick: (datepicker) => datepicker.clear()
                    },
                    {
                        content: eventDates.dataset.doneLabel,
                        attrs: {type: 'button'},
                        onClick: (datepicker) => {
                            datepicker.hide();
                            eventDates.focus();
                        }
                    }
                ],
                onBeforeSelect: ({datepicker}) => {
                    if (datepicker.selectedDates.length >= 100) {
                        status.textContent = eventDates.dataset.limitMessage;
                        return false;
                    }
                    return true;
                },
                onSelect: ({date}) => {
                    rawInput = date.map(formatDate).sort().join(', ');
                    eventDates.value = rawInput;
                    updateDates();
                },
                onFocus: ({date}) => {
                    focusStatus.textContent = date.toLocaleDateString(
                        'ko-KR', {dateStyle: 'full'}
                    );
                },
                onShow: () => {
                    eventDates.setAttribute('aria-expanded', 'true');
                    picker.setFocusDate(picker.focusDate || picker.selectedDates[0] || picker.viewDate);
                    picker.$datepicker.setAttribute('role', 'dialog');
                    picker.$datepicker.setAttribute('aria-label', eventDates.dataset.calendarLabel);
                    picker.$datepicker.querySelector('[data-action="prev"]')
                        .setAttribute('aria-label', eventDates.dataset.prevLabel);
                    picker.$datepicker.querySelector('[data-action="next"]')
                        .setAttribute('aria-label', eventDates.dataset.nextLabel);
                },
                onHide: () => eventDates.setAttribute('aria-expanded', 'false')
            });
            // 달력 초기화에 성공한 경우에만 가상 키보드를 숨겨 수동 입력 대체 경로를 유지한다.
            eventDates.inputMode = 'none';
            eventDates.setAttribute('aria-haspopup', 'dialog');
            eventDates.setAttribute('aria-expanded', 'false');

            const synchronizePicker = () => {
                rawInput = eventDates.value;
                const dates = parseDates(rawInput);
                picker.clear({silent: true}).then(() => {
                    eventDates.value = rawInput;
                });
                if (dates?.length) {
                    picker.selectDate(dates.slice(0, 100), {silent: true});
                }
                updateDates();
            };
            eventDates.addEventListener('input', synchronizePicker);
            eventDates.addEventListener('change', synchronizePicker);
            eventDates.addEventListener('keydown', (event) => {
                if (!picker.visible && ['Enter', 'ArrowDown'].includes(event.key)) {
                    event.preventDefault();
                    event.stopImmediatePropagation();
                    picker.show();
                } else if (picker.visible && event.key === 'Enter') {
                    event.preventDefault();
                } else if (picker.visible && event.key === 'Escape') {
                    event.preventDefault();
                    event.stopImmediatePropagation();
                    picker.hide();
                    eventDates.focus();
                } else if (!picker.visible && event.key.startsWith('Arrow')) {
                    event.stopImmediatePropagation();
                }
            }, true);
        } else {
            eventDates.addEventListener('input', updateDates);
        }
    }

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
