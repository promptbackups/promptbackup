// /feedback: rate PromptBackup from 1 to 5 stars with an optional comment. One rating per account (sending again
// replaces it); only the site admin sees it. The stars are a radio group, so arrow keys and screen readers work.
import { signOut } from '@firebase/auth';
import { $, ApiError, api, auth, currentUser, needsConfirming, show } from './firebase.js';

const WORDS = ['', 'Poor', 'Fair', 'Good', 'Very good', 'Excellent'];
const date = iso => new Date(iso).toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' });
const say = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};

const form = $('feedback-form');
const stars = [...form.querySelectorAll('input[name="rating"]')];
let chosen = 0;

const paint = n => stars.forEach(input => input.nextElementSibling.classList.toggle('lit', Number(input.value) <= n));
function choose(n) {
    chosen = n;
    paint(n);
    $('rating-words').textContent = n ? `${n} of 5: ${WORDS[n]}` : '';
}
for (const input of stars) {
    input.addEventListener('change', () => {
        choose(Number(input.value));
        say(''); // a "choose a rating" message is answered now
    });
    input.nextElementSibling.addEventListener('mouseenter', () => paint(Number(input.value)));
    input.nextElementSibling.addEventListener('mouseleave', () => paint(chosen));
}

function showSaved(saved) {
    if (!saved) return;
    const input = stars.find(i => Number(i.value) === saved.rating);
    if (input) input.checked = true;
    choose(saved.rating);
    $('comment').value = saved.comment;
    $('send').textContent = 'Update feedback';
    $('saved-at').textContent = `You rated PromptBackup on ${date(saved.updatedAt)}. Send it again to change it.`;
    show('saved-at');
}

async function failed(e) {
    if (e instanceof ApiError && e.status === 401) {
        await signOut(auth);
        location.replace('/signin?next=feedback');
        return;
    }
    if (e instanceof ApiError && e.code === 'unverified') {
        form.hidden = true;
        $('unverified-email').textContent = auth.currentUser?.email ?? '';
        show('unverified');
    }
    say(e.message, 'error');
}

form.addEventListener('submit', async e => {
    e.preventDefault();
    if (!chosen) {
        say('Choose a rating from 1 to 5 stars.', 'error');
        stars[0].focus();
        return;
    }
    const label = $('send').textContent;
    $('send').disabled = true;
    $('send').textContent = 'Sending…';
    say('');
    try {
        const { feedback } = await api('PUT', '/feedback', { rating: chosen, comment: $('comment').value });
        showSaved(feedback);
        say(`Thanks, your rating is saved: ${feedback.rating} of 5.`, 'ok');
    } catch (err) {
        $('send').textContent = label;
        await failed(err);
    } finally {
        $('send').disabled = false;
    }
});

const user = await currentUser();
if (!user) {
    say('');
    show('signed-out');
} else if (needsConfirming(user)) {
    say('');
    $('unverified-email').textContent = user.email;
    show('unverified');
} else {
    try {
        const { feedback } = await api('GET', '/feedback');
        showSaved(feedback);
        say('');
        form.hidden = false;
    } catch (e) {
        await failed(e);
    }
}
