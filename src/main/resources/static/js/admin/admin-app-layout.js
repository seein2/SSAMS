(() => {
    const navigation = document.querySelector('.app-navigation');
    const main = document.querySelector('main');

    if (!navigation || !main) {
        return;
    }

    const originalPosition = document.createComment('app-navigation-position');
    const mobileViewport = window.matchMedia('(max-width: 767px)');
    navigation.before(originalPosition);

    const synchronizeNavigationPosition = () => {
        if (mobileViewport.matches) {
            main.after(navigation);
            return;
        }

        originalPosition.after(navigation);
    };

    synchronizeNavigationPosition();
    if (typeof mobileViewport.addEventListener === 'function') {
        mobileViewport.addEventListener('change', synchronizeNavigationPosition);
    } else {
        mobileViewport.addListener(synchronizeNavigationPosition);
    }

    const errorSummary = document.querySelector('.admin-app-page .alert.error[tabindex="-1"]');
    if (errorSummary) {
        errorSummary.focus();
    }
})();
