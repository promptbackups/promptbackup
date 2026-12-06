// Prompt Backup: picks the light or the dark theme before the page is drawn, so a dark page never flashes white.
// The same rule as themeFor() in app.js: the theme picked with the top bar's moon, else the computer's.
(() => {
    let picked = null;
    try {
        picked = localStorage.getItem('promptbackup.theme');
    } catch {
        // storage switched off: the computer's theme
    }
    const dark = picked === 'dark' || (picked !== 'light' && matchMedia('(prefers-color-scheme: dark)').matches);
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
})();
