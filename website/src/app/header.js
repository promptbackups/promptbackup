// Pages without their own script (home, license, privacy, 404): just the header's sign-in state.
// No account refresh here; that happens on the pages that need a confirmed address.
import { currentUser } from './firebase.js';

await currentUser({ fresh: false });
