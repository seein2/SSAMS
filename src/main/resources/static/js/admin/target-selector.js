document.querySelectorAll('[data-target-search]').forEach((search) => {
    const count = search.parentElement.querySelector('[data-notice-selected-count], [data-selected-target-count]');
    const list = search.closest('fieldset').querySelector('[data-notice-target-list], [data-event-target-list]');
    const options = Array.from(list.querySelectorAll('label'));
    const chips = document.createElement('div');
    chips.className = 'target-chips';
    const empty = document.createElement('p');
    empty.className = 'field-help';
    empty.textContent = search.dataset.empty;
    list.before(chips, empty);

    function filter() {
        const query = search.value.trim().toLowerCase();
        for (const option of options) {
            option.hidden = !option.textContent.toLowerCase().includes(query);
        }
        empty.hidden = options.some((option) => !option.hidden);
    }

    function showSelection() {
        chips.replaceChildren();
        for (const option of options) {
            const checkbox = option.querySelector('input[type="checkbox"]');
            if (!checkbox.checked) continue;
            const name = option.textContent.trim();
            const chip = document.createElement('button');
            chip.type = 'button';
            chip.textContent = name + ' ×';
            chip.setAttribute('aria-label', name + ' ' + search.dataset.remove);
            chip.addEventListener('click', () => {
                checkbox.click();
                search.focus();
            });
            chips.append(chip);
        }
        count.textContent = chips.childElementCount;
        chips.hidden = !chips.childElementCount;
    }

    search.hidden = false;
    search.addEventListener('input', filter);
    search.addEventListener('keydown', (event) => {
        if (event.key === 'Enter') event.preventDefault();
    });
    list.addEventListener('change', showSelection);
    filter();
    showSelection();
});
