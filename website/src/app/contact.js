// /contact: a message for the site admin, signed in or not (the API keeps bots and floods out). A signed-in
// person's address is filled in for them.
import { $, api, currentUser, show } from './firebase.js';

const say = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};

const form = $('contact-form');
let signedInEmail = '';

form.addEventListener('submit', async e => {
    e.preventDefault();
    const data = new FormData(form);
    const email = String(data.get('email') ?? '').trim();
    $('send').disabled = true;
    $('send').textContent = 'Sending…';
    say('');
    try {
        await api('POST', '/contact', {
            email, topic: data.get('topic'), message: data.get('message'),
            // the trap field only bots fill in; its name is one that browsers and password managers don't autofill
            website: data.get('pb_trap'),
        });
        $('sent-email').textContent = email;
        $('title').textContent = 'Message sent';
        form.hidden = true;
        show('intro', false);
        show('sent');
        $('another').focus();
    } catch (err) {
        say(err.message, 'error');
    } finally {
        $('send').disabled = false;
        $('send').textContent = 'Send message';
    }
});

$('another').addEventListener('click', () => {
    form.reset();
    $('email').value = signedInEmail;
    $('title').textContent = 'Contact us';
    show('sent', false);
    show('intro');
    form.hidden = false;
    $('message').focus();
});

const user = await currentUser({ fresh: false }).catch(() => null);
if (user?.email) {
    signedInEmail = user.email;
    if (!$('email').value) $('email').value = user.email;
}
