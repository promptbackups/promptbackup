// Counts one page view: which page and which site linked here. No cookies, no IDs, nothing stored in the browser.
// Browsers that send Global Privacy Control or Do Not Track are not counted.
const optedOut = navigator.globalPrivacyControl === true || navigator.doNotTrack === '1' || window.doNotTrack === '1';
if (!optedOut) {
    const body = JSON.stringify({ p: location.pathname, r: document.referrer });
    const blob = new Blob([body], { type: 'application/json' });
    if (!navigator.sendBeacon?.('/api/hit', blob)) {
        fetch('/api/hit', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body, keepalive: true }).catch(() => {});
    }
}
