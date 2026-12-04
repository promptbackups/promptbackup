// Roles on promptbackups.com: every account is a "user"; the confirmed accounts listed here are "admin".
// The list is the Firestore document config/roles, field `admins` (email addresses), read by the `api` function on
// every check, so a change applies at once. Uses your gcloud sign-in (gcloud auth print-access-token).
//
//   node website/scripts/roles.mjs list
//   node website/scripts/roles.mjs add-admin <email>
//   node website/scripts/roles.mjs remove-admin <email>
import { execSync } from 'node:child_process';
import { readFileSync } from 'node:fs';

const project = JSON.parse(readFileSync(new URL('../.firebaserc', import.meta.url), 'utf8')).projects.default;
const doc = `https://firestore.googleapis.com/v1/projects/${project}/databases/(default)/documents/config/roles`;
const [command, address] = process.argv.slice(2);
const usage = 'usage: node website/scripts/roles.mjs list | add-admin <email> | remove-admin <email>';

const token = execSync('gcloud auth print-access-token', { encoding: 'utf8', stdio: ['ignore', 'pipe', 'inherit'] }).trim();
const headers = { Authorization: `Bearer ${token}`, 'x-goog-user-project': project, 'Content-Type': 'application/json' };

async function readAdmins() {
    const res = await fetch(doc, { headers });
    if (res.status === 404) return { admins: [], updateTime: null };
    if (!res.ok) throw new Error(`reading config/roles failed: ${res.status} ${await res.text()}`);
    const body = await res.json();
    const values = body.fields?.admins?.arrayValue?.values ?? [];
    return { admins: values.map(v => v.stringValue).filter(Boolean), updateTime: body.updateTime };
}

async function writeAdmins(admins, updateTime) {
    // only if nobody changed the document since we read it
    const precondition = updateTime ? `&currentDocument.updateTime=${encodeURIComponent(updateTime)}` : '&currentDocument.exists=false';
    const res = await fetch(`${doc}?updateMask.fieldPaths=admins${precondition}`, {
        method: 'PATCH',
        headers,
        body: JSON.stringify({ fields: { admins: { arrayValue: { values: admins.map(stringValue => ({ stringValue })) } } } }),
    });
    if (!res.ok) throw new Error(`writing config/roles failed: ${res.status} ${await res.text()}`);
}

const show = admins => console.log(admins.length ? `Admins (${project}):\n${admins.map(a => `  ${a}`).join('\n')}` : `No admins in ${project}: every account is a user.`);

if (command === 'list') {
    show((await readAdmins()).admins);
} else if (command === 'add-admin' || command === 'remove-admin') {
    const email = address?.trim().toLowerCase();
    if (!email || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
        console.error(usage);
        process.exit(2);
    }
    const { admins, updateTime } = await readAdmins();
    const others = admins.filter(a => a.toLowerCase() !== email);
    const next = command === 'add-admin' ? [...others, email] : others;
    await writeAdmins(next, updateTime);
    console.log(command === 'add-admin' ? `${email} is now an admin.` : `${email} is now a user.`);
    show(next);
} else {
    console.error(usage);
    process.exit(2);
}
