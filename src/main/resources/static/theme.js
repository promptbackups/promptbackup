// Prompt Backup: picks the light or the dark theme before the page is drawn, so a dark page never flashes white.
// The same rule as themeFor() in app.js: the theme picked with the top bar's moon, else the computer's.
// It also hides the sidebar before the page is drawn when it was hidden with the top bar's sidebar button
// (sidebarHiddenFor() in app.js), so it never shows for a moment.
(() => {
    let picked = null;
    let sidebar = null;
    try {
        picked = localStorage.getItem('promptbackup.theme');
        sidebar = localStorage.getItem('promptbackup.sidebar');
    } catch {
        // storage switched off: the computer's theme, the sidebar shown
    }
    const dark = picked === 'dark' || (picked !== 'light' && matchMedia('(prefers-color-scheme: dark)').matches);
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    if (sidebar === 'hidden') document.documentElement.dataset.sidebar = 'hidden';
})();
