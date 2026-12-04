// Google One Tap: the "Continue as <name>" card for visitors who are already signed in to Google in this browser.
// One click gives a Google ID token, which signs in to Firebase like the "Continue with Google" button does.
// Used only on /signin, so the product pages never load Google's script. __GOOGLE_CLIENT_ID__ (the project's web
// OAuth client, public by design) comes from website/build.mjs; it is empty for emulator builds, which turns this off.
import { GoogleAuthProvider, signInWithCredential } from '@firebase/auth';
import { auth } from './firebase.js';

/* global __GOOGLE_CLIENT_ID__ */
const GSI_SRC = 'https://accounts.google.com/gsi/client';

/**
 * Shows the One Tap card. `onSignedIn(user)` runs after a successful sign-in, `onError(error)` after a failed one.
 * Does nothing when no client id is configured or Google's script can't load (blocked, offline).
 */
export function offerOneTap({ onSignedIn, onError }) {
    if (!__GOOGLE_CLIENT_ID__) return;
    const script = document.createElement('script');
    script.src = GSI_SRC;
    script.async = true;
    script.addEventListener('load', () => {
        const id = window.google?.accounts?.id;
        if (!id) return;
        id.initialize({
            client_id: __GOOGLE_CLIENT_ID__,
            callback: async ({ credential }) => {
                if (!credential) return;
                try {
                    const { user } = await signInWithCredential(auth, GoogleAuthProvider.credential(credential));
                    onSignedIn(user);
                } catch (e) {
                    onError(e);
                }
            },
            auto_select: false,          // always a deliberate click, never a silent sign-in
            cancel_on_tap_outside: true,
            use_fedcm_for_prompt: true,  // Chrome's way of showing it without third-party cookies
            context: 'signin',
            itp_support: true,
        });
        id.prompt();
    }, { once: true });
    document.head.appendChild(script);
}

/** Closes the card, e.g. once the visitor has signed in another way. */
export function closeOneTap() {
    try {
        window.google?.accounts?.id?.cancel();
    } catch {
        // Google's script never loaded: nothing to close
    }
}
