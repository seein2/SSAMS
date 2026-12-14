(() => {
    const form = document.querySelector('.child-management-search');
    const name = form.elements.namedItem('name');
    const list = document.querySelector('.child-management-list');
    const empty = document.querySelector('[data-no-match]');

    function filter() {
        const query = name.value.trim().toLowerCase();
        const status = form.elements.status.value;
        for (const row of list.children) {
            const childName = row.querySelector('[data-child-name]').textContent;
            row.hidden = (status && row.dataset.status !== status)
                || !childName.toLowerCase().includes(query);
        }
        empty.hidden = !list.children.length || !!list.querySelector('li:not([hidden])');
    }

    async function initialize() {
        // 기존 검색 주소로 진입한 경우에만 필터 해제에 필요한 전체 명단을 가져온다.
        if (list.dataset.filtered === 'true') {
            try {
                const response = await fetch(form.action);
                const page = new DOMParser().parseFromString(await response.text(), 'text/html');
                const all = page.querySelector('.child-management-list');
                if (!response.ok || !all) throw new Error();
                list.replaceChildren(...all.children);
            } catch {
                form.addEventListener('change', () => form.requestSubmit());
                return;
            }
        }
        form.addEventListener('input', filter);
        form.addEventListener('submit', event => event.preventDefault());
        window.addEventListener('pageshow', filter);
        if (list.children.length) filter();
    }

    initialize();
})();
