(() => {
    const inPlaceForms = document.querySelectorAll('form[data-language-in-place="true"]');
    if (inPlaceForms.length === 0) {
        return;
    }

    const status = document.querySelector('.language-switcher-status');

    const translatedValue = (element, language) => (
        language === 'en' ? element.dataset.i18nEn : element.dataset.i18nKo
    );

    const applyLanguage = (language) => {
        document.documentElement.lang = language;

        document.querySelectorAll('[data-i18n-ko][data-i18n-en]').forEach((element) => {
            const value = translatedValue(element, language);
            const attribute = element.dataset.i18nAttribute;
            if (attribute) {
                element.setAttribute(attribute, value);
            } else {
                element.textContent = value;
            }
        });

        document.querySelectorAll('[data-language-option]').forEach((button) => {
            const selected = button.dataset.languageOption === language;
            button.classList.toggle('is-active', selected);
            button.setAttribute('aria-pressed', String(selected));
            const ariaLabel = language === 'en'
                ? button.dataset.i18nAriaEn
                : button.dataset.i18nAriaKo;
            button.setAttribute('aria-label', ariaLabel);
        });
    };

    const showStatus = (language, succeeded) => {
        if (!status) {
            return;
        }
        const result = succeeded ? 'Success' : 'Failure';
        const suffix = language === 'en' ? 'En' : 'Ko';
        status.textContent = status.dataset[`language${result}${suffix}`];
        status.hidden = false;
    };

    inPlaceForms.forEach((form) => {
        form.addEventListener('submit', async (event) => {
            event.preventDefault();
            const language = form.elements.language.value === 'en' ? 'en' : 'ko';
            const formData = new FormData(form);
            formData.set('inPlace', 'true');
            const buttons = document.querySelectorAll('.language-option');
            buttons.forEach((button) => button.disabled = true);

            try {
                const response = await fetch(form.action, {
                    method: 'POST',
                    body: formData,
                    credentials: 'same-origin',
                    headers: {'X-Requested-With': 'XMLHttpRequest'}
                });
                if (!response.ok) {
                    throw new Error('Language update failed');
                }
                applyLanguage(language);
                showStatus(language, true);
            } catch (error) {
                showStatus(document.documentElement.lang === 'en' ? 'en' : 'ko', false);
            } finally {
                buttons.forEach((button) => button.disabled = false);
            }
        });
    });
})();
