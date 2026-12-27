(() => {
    const key = 'blinkut-theme';
    const preference = matchMedia('(prefers-color-scheme: dark)');
    let selected;
    try {
        const saved = localStorage.getItem(key);
        if (saved === 'dark' || saved === 'light') selected = saved;
    } catch {
        // The theme still works when browser storage is unavailable.
    }
    function applyTheme() {
        const theme = selected || (preference.matches ? 'dark' : 'light');
        document.documentElement.dataset.bsTheme = theme;
        document.querySelector('meta[name="theme-color"]')?.setAttribute('content', theme === 'dark' ? '#0b1210' : '#10241e');
        const button = document.getElementById('theme-toggle');
        if (button) {
            button.setAttribute('aria-pressed', String(theme === 'dark'));
            button.firstElementChild.textContent = theme === 'dark' ? '☀' : '☾';
            button.title = theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode';
        }
    }
    applyTheme();
    preference.addEventListener('change', applyTheme);
    window.addEventListener('storage', event => {
        if (event.key !== key) return;
        selected = event.newValue === 'dark' || event.newValue === 'light' ? event.newValue : undefined;
        applyTheme();
    });
    document.addEventListener('DOMContentLoaded', () => {
        applyTheme();
        document.getElementById('theme-toggle').addEventListener('click', () => {
            selected = document.documentElement.dataset.bsTheme === 'dark' ? 'light' : 'dark';
            try { localStorage.setItem(key, selected); } catch { /* Keep the in-page preference. */ }
            applyTheme();
        });
    });
})();
