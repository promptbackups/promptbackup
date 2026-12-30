// Builds promptbackups.com into website/dist (Firebase Hosting) and website/functions/release.json (the Cloud
// Function's record of the current setup).
//
//   node website/build.mjs [--emulators] [--setup <PromptBackup-Setup-x.exe>] [--chrome <url>] [--email <address>]
//
// - The setup: version, size and SHA-256 come from the setup file (default: the newest
//   installer/dist/PromptBackup-Setup-*.exe). The file itself never goes into dist: it lives in Cloud Storage and is
//   downloaded through a short-lived link from the `api` function. Only the versions given to the Microsoft Store
//   (STORE_RELEASES below, releases.mjs) are copied into dist/releases/, as the Store needs a fixed link per version.
// - Firebase web config: website/firebase-config.json (public values from the Firebase console). With --emulators
//   the pages use the local Auth emulator and the demo project instead.
// - --chrome: the extension's Chrome Web Store page; until it exists the page explains "Load unpacked".
// - --email: the contact address in the footer.
// - license.html is made from docs/legal/license.md and privacy.html from docs/legal/privacy-policy.md (both
//   rendered by the app's own markdown.js), so each text has one source. The build warns while they contain [PLACEHOLDERS].
// - sitemap.xml and robots.txt are made from the pages (seo.mjs): every page is listed unless it carries noindex.
// - Each page's title, description, canonical address and link-preview tags come from META below (seo.mjs); the build
//   fails if a public page has no description or shares a title or description with another. The home page also gets
//   structured data, its FAQ part made from the questions on the page. The preview image is src/assets/social-card.png
//   (node website/scripts/social-card.mjs draws it).
import { createHash } from 'node:crypto';
import { copyFileSync, cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { basename, dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import { build } from 'esbuild';
import { STORE_FOLDER, storeReleaseFiles } from './releases.mjs';
import { faqData, headTags, jsonLd, searchEngineFiles, seoProblems } from './seo.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const root = dirname(here);
const src = join(here, 'src');
const dist = join(here, 'dist');
const SITE = 'https://promptbackups.com'; // www.promptbackups.com redirects here
// the Docker Hub image the /docker page and docker-compose.yml offer (docker/README.md builds and pushes it)
const DOCKER_IMAGE = 'connctedkart/promptbackup';
// the newest version of that image on Docker Hub, which the /kubernetes manifest pins. The setup can be newer: raise
// this after pushing the image, never before, or the manifest names an image nobody can pull.
const DOCKER_VERSION = '1.29.0';
// The setups given to the Microsoft Store, served at https://promptbackups.com/releases/<setup> (no download limit:
// the Store downloads from there on every install): version → the SHA-256 the build printed for it. Add a version
// when submitting it; remove the older one only after the Store has certified the newer (docs/store/microsoft-store.md).
const STORE_RELEASES = {};
const { renderMarkdown } = createRequire(import.meta.url)(join(root, 'src/main/resources/static/markdown.js'));

const { values: args } = parseArgs({
    options: {
        setup: { type: 'string' },
        chrome: { type: 'string' },
        email: { type: 'string' },
        emulators: { type: 'boolean', default: false },
    },
});

const escapeHtml = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const warnings = [];

// ------------------------------------------------------------------------------------------------ the setup
function newestSetup() {
    const folder = join(root, 'installer', 'dist');
    const files = existsSync(folder) ? readdirSync(folder).filter(f => /^PromptBackup-Setup-.+\.exe$/.test(f)) : [];
    if (!files.length) throw new Error('No installer/dist/PromptBackup-Setup-*.exe: build it first (installer\\build.ps1) or pass --setup');
    return files.map(f => join(folder, f)).sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
}
const setup = args.setup ?? newestSetup();
const fileName = basename(setup);
const version = /^PromptBackup-Setup-(.+)\.exe$/.exec(fileName)?.[1];
if (!version) throw new Error(`Not a PromptBackup setup file name: ${fileName}`);
const bytes = readFileSync(setup);
const sha256 = createHash('sha256').update(bytes).digest('hex').toUpperCase();
const release = { file: fileName, version, size: bytes.length, sha256 };

// ------------------------------------------------------------------------------------------------ Firebase
const AUTH_EMULATOR = '127.0.0.1:9099';
const configFile = join(here, 'firebase-config.json');
let firebaseConfig;
let googleClientId = ''; // One Tap needs real Google sign-in, so emulator builds go without
if (args.emulators) {
    firebaseConfig = { apiKey: 'demo-api-key', authDomain: 'localhost', projectId: 'demo-promptbackups', appId: 'demo-app' };
} else if (existsSync(configFile)) {
    firebaseConfig = JSON.parse(readFileSync(configFile, 'utf8'));
    for (const key of ['apiKey', 'authDomain', 'projectId', 'appId']) {
        if (!firebaseConfig[key]) throw new Error(`${relative(root, configFile)} has no "${key}"`);
    }
    // the web OAuth client Firebase made for Google sign-in, for Google One Tap on /signin (public value)
    googleClientId = firebaseConfig.googleClientId ?? '';
    delete firebaseConfig.googleClientId;
    if (!googleClientId) warnings.push(`${relative(root, configFile)} has no "googleClientId": no Google One Tap`);
} else {
    throw new Error(`No ${relative(root, configFile)}: copy the web app config from the Firebase console (see website/README.md), or build with --emulators`);
}

/** The pages' Content-Security-Policy: our own files, plus what Firebase sign-in needs. */
function contentSecurityPolicy() {
    const connect = ["'self'", 'https://identitytoolkit.googleapis.com', 'https://securetoken.googleapis.com'];
    const frames = ["'self'", `https://${firebaseConfig.authDomain}`];
    if (args.emulators) {
        connect.push(`http://${AUTH_EMULATOR}`);
        frames.push(`http://${AUTH_EMULATOR}`);
    }
    return [
        "default-src 'none'",
        "script-src 'self' https://apis.google.com https://accounts.google.com/gsi/client", // Google sign-in, One Tap
        `connect-src ${connect.join(' ')} https://accounts.google.com/gsi/`,
        `frame-src ${frames.join(' ')} https://accounts.google.com/gsi/`,
        "img-src 'self' data:",
        "media-src 'self'", // the video on the home page, and its captions
        // Google's One Tap script sets one fixed inline style; allow exactly that (by hash), not inline styles in general
        "style-src 'self' https://accounts.google.com/gsi/style 'unsafe-hashes' 'sha256-88QphsXJQwxKP9xXR175ZSMzpaq6Swzj9u3QQ+G2Wig='",
        "font-src 'self'",
        "form-action 'none'",
        "base-uri 'none'",
    ].join('; ');
}

// ------------------------------------------------------------------------------------------------ page values
const chromeStep = args.chrome
    ? `<p><a class="btn btn-primary" href="${escapeHtml(args.chrome)}">Add it from the Chrome Web Store</a></p>`
    : '<ol class="install-steps">'
        + '<li><p>Open <code>chrome://extensions</code> and turn on <strong>Developer mode</strong></p></li>'
        + '<li><p>Click <strong>Load unpacked</strong></p></li>'
        + '<li><p>Choose the folder <code class="path">C:\\<wbr>Program Files\\<wbr>PromptBackup\\<wbr>chrome-extension</code></p></li>'
        + '</ol>';
if (!args.chrome) warnings.push('no --chrome: the install steps explain "Load unpacked" instead of linking the Chrome Web Store');

const values = {
    VERSION: escapeHtml(version),
    SIZE_MB: String(Math.round(bytes.length / 1048576)),
    SHA256: sha256,
    FILE_NAME: escapeHtml(fileName),
    CHROME_STEP: chromeStep,
    SUPPORT_EMAIL: escapeHtml(args.email ?? '[SUPPORT EMAIL]'),
    YEAR: String(new Date().getFullYear()),
    DOCKER_IMAGE: escapeHtml(DOCKER_IMAGE),
    CSP: `    <meta http-equiv="Content-Security-Policy" content="${contentSecurityPolicy()}">`,
    // one header for every page: the same entries in the same order wherever a visitor is
    HEADER: readFileSync(join(src, 'header.html'), 'utf8').trimEnd(),
};

function fill(template, extra = {}) {
    const all = { ...values, ...extra };
    return template.replace(/\{\{([A-Z0-9_]+)\}\}/g, (m, key) => {
        if (!(key in all)) throw new Error(`Unknown template value {{${key}}}`);
        return all[key];
    });
}

// ------------------------------------------------------------------------------------------------ legal pages
// ------------------------------------------------------------------------------------------------ write dist
// empty dist rather than delete it: a preview server may have it as its working folder (Windows won't remove that)
mkdirSync(dist, { recursive: true });
for (const entry of readdirSync(dist)) rmSync(join(dist, entry), { recursive: true, force: true });
cpSync(join(src, 'assets'), join(dist, 'assets'), { recursive: true });
copyFileSync(join(src, 'styles.css'), join(dist, 'styles.css'));
copyFileSync(join(src, 'home.css'), join(dist, 'home.css'));
copyFileSync(join(root, 'installer', 'THIRD-PARTY-NOTICES.txt'), join(dist, 'third-party-notices.txt'));

// the sign-in scripts: one module per page, sharing the Firebase code; hashed names, so the week-long cache is safe
const bundled = await build({
    entryPoints: {
        signin: join(src, 'app', 'signin.js'),
        download: join(src, 'app', 'download.js'),
        account: join(src, 'app', 'account.js'),
        admin: join(src, 'app', 'admin.js'),
        contact: join(src, 'app', 'contact.js'),
        feedback: join(src, 'app', 'feedback.js'),
        ideas: join(src, 'app', 'ideas.js'),
        hit: join(src, 'app', 'hit.js'),
        header: join(src, 'app', 'header.js'),
    },
    outdir: join(dist, 'assets', 'js'),
    entryNames: '[name]-[hash]',
    chunkNames: 'shared-[hash]',
    bundle: true,
    splitting: true,
    format: 'esm',
    platform: 'browser',
    target: ['chrome109', 'edge109', 'firefox115', 'safari16'],
    minify: true,
    legalComments: 'eof', // keeps Firebase's Apache-2.0 notices
    define: {
        __FIREBASE_CONFIG__: JSON.stringify(firebaseConfig),
        __AUTH_EMULATOR__: JSON.stringify(args.emulators ? `http://${AUTH_EMULATOR}` : ''),
        __GOOGLE_CLIENT_ID__: JSON.stringify(googleClientId),
    },
    metafile: true,
    logLevel: 'warning',
});
const scriptFor = name => {
    const [out] = Object.entries(bundled.metafile.outputs).find(([, o]) => o.entryPoint?.endsWith(`app/${name}.js`)) ?? [];
    if (!out) throw new Error(`esbuild wrote no ${name} bundle`);
    return `    <script type="module" src="/${relative(dist, join(here, out)).replace(/\\/g, '/')}"></script>`;
};

// every public page counts its view (page, day, referring site; see src/app/hit.js); /admin doesn't
const hit = scriptFor('hit');
const header = `${hit}\n${scriptFor('header')}`; // pages without their own script still show who is signed in
const pageTemplate = readFileSync(join(src, 'page.html'), 'utf8');
const fragment = name => fill(readFileSync(join(src, 'pages', `${name}.html`), 'utf8'));
const back = '<a class="back" href="/">Back to PromptBackup</a>';
// what search engines and link previews show for each page (seo.mjs). index: false keeps a page out of search:
// pages behind sign-in, and /download, which starts the download as soon as it opens.
const META = {
    'index.html': {
        path: '/', title: 'PromptBackup: save and search your Claude Code and Copilot chats',
        description: 'Free Windows app that keeps a copy of every Claude Code, GitHub Copilot and ChatGPT answer on your '
            + 'own PC, so you can search them later. Nothing leaves your computer unless you turn on sync.',
    },
    'ideas.html': {
        path: '/ideas', title: 'Ideas and feature requests: PromptBackup',
        description: 'Suggest features for PromptBackup and vote for the ones you want most. See what is planned and what is done.',
    },
    'kubernetes.html': {
        path: '/kubernetes', title: 'Run PromptBackup on Kubernetes',
        description: 'Run PromptBackup and its PostgreSQL 17 on your Kubernetes cluster, so several computers on your '
            + 'network share one searchable history of AI answers.',
    },
    'docker.html': {
        path: '/docker', title: 'Run PromptBackup in Docker on Linux, macOS or Windows',
        description: 'Run PromptBackup and its PostgreSQL database with Docker Compose, then connect Claude Code, '
            + 'GitHub Copilot and Claude Desktop. Your answers stay on your computer unless you turn on sync.',
    },
    'source.html': {
        path: '/source', title: 'Run PromptBackup from its source code with Java and Spring Boot',
        description: 'Run PromptBackup from its source code as a Spring Boot app with Java 21 on Windows, macOS or '
            + 'Linux, also where Smart App Control blocks the setup, then connect your AI tools.',
    },
    'contact.html': {
        path: '/contact', title: 'Contact us: PromptBackup',
        description: 'Write to us about a problem with the PromptBackup download or install, a question, or anything else.',
    },
    'feedback.html': {
        path: '/feedback', title: 'Rate PromptBackup',
        description: 'Rate PromptBackup from 1 to 5 stars and tell us how it works for you.',
    },
    'license.html': {
        path: '/license', title: 'License: PromptBackup',
        description: 'PromptBackup is free and open source software under the GNU General Public License, version 3 or later.',
    },
    'privacy.html': {
        path: '/privacy', title: 'Privacy policy: PromptBackup',
        description: 'What PromptBackup and promptbackups.com keep about you. Your prompts, answers and notes stay on your own PC unless you turn on sync.',
    },
    'download.html': { path: '/download', title: 'Download PromptBackup for Windows', index: false },
    'signin.html': { path: '/signin', title: 'Sign in: PromptBackup', index: false },
    'account.html': { path: '/account', title: 'Your account: PromptBackup', index: false },
    'admin.html': { path: '/admin', title: 'Admin: PromptBackup', index: false },
    '404.html': { path: '/404', title: 'Page not found: PromptBackup', index: false },
};
const problems = seoProblems(Object.values(META));
if (problems.length) throw new Error(`Page titles and descriptions: ${problems.join('; ')}`);
const meta = name => headTags({ site: SITE, ...META[name] });

const home = fill(readFileSync(join(src, 'index.html'), 'utf8'), { HIT: header, META: meta('index.html'), STRUCTURED_DATA: '' });
const structuredData = [
    {
        '@context': 'https://schema.org', '@type': 'WebSite', name: 'PromptBackup', url: `${SITE}/`,
    },
    {
        '@context': 'https://schema.org',
        '@type': 'SoftwareApplication',
        name: 'PromptBackup',
        url: `${SITE}/`,
        description: META['index.html'].description,
        applicationCategory: 'DeveloperApplication',
        operatingSystem: 'Windows 10, Windows 11',
        softwareVersion: version,
        fileSize: `${values.SIZE_MB} MB`,
        offers: { '@type': 'Offer', price: '0', priceCurrency: 'USD' },
        image: `${SITE}/assets/social-card.png`,
        screenshot: [`${SITE}/assets/app-search.webp`, `${SITE}/assets/app-answer.webp`],
    },
    faqData(home.slice(home.indexOf('id="faq"'))),
].map(data => `    ${jsonLd(data)}`).join('\n');

const pages = {
    'index.html': fill(readFileSync(join(src, 'index.html'), 'utf8'), { HIT: header, META: meta('index.html'), STRUCTURED_DATA: structuredData }),
    'license.html': fill(pageTemplate, {
        META: meta('license.html'), HEAD: header, MAIN_CLASS: 'legal',
        CONTENT: renderMarkdown(readFileSync(join(root, 'docs', 'legal', 'license.md'), 'utf8')) + back,
    }),
    'privacy.html': fill(pageTemplate, {
        META: meta('privacy.html'), HEAD: header, MAIN_CLASS: 'legal',
        CONTENT: renderMarkdown(readFileSync(join(root, 'docs', 'legal', 'privacy-policy.md'), 'utf8')) + back,
    }),
    'signin.html': fill(pageTemplate, { META: meta('signin.html'), HEAD: `${scriptFor('signin')}
${hit}`, MAIN_CLASS: 'app-page', CONTENT: fragment('signin') }),
    'download.html': fill(pageTemplate, { META: meta('download.html'), HEAD: `${scriptFor('download')}
${hit}`, MAIN_CLASS: 'app-page', CONTENT: fragment('download') }),
    'account.html': fill(pageTemplate, { META: meta('account.html'), HEAD: `${scriptFor('account')}
${hit}`, MAIN_CLASS: 'app-page', CONTENT: fragment('account') }),
    'admin.html': fill(pageTemplate, {
        META: meta('admin.html'), HEAD: scriptFor('admin'), MAIN_CLASS: 'admin-page', CONTENT: fragment('admin'),
    }),
    'contact.html': fill(pageTemplate, { META: meta('contact.html'), HEAD: `${scriptFor('contact')}
${hit}`, MAIN_CLASS: 'app-page', CONTENT: fragment('contact') }),
    'feedback.html': fill(pageTemplate, { META: meta('feedback.html'), HEAD: `${scriptFor('feedback')}
${hit}`, MAIN_CLASS: 'app-page', CONTENT: fragment('feedback') }),
    'ideas.html': fill(pageTemplate, { META: meta('ideas.html'), HEAD: `${scriptFor('ideas')}
${hit}`, MAIN_CLASS: 'app-page wide-page', CONTENT: fragment('ideas') }),
    'docker.html': fill(pageTemplate, { META: meta('docker.html'), HEAD: header, MAIN_CLASS: 'app-page wide-page guide', CONTENT: fragment('docker') }),
    'kubernetes.html': fill(pageTemplate, { META: meta('kubernetes.html'), HEAD: header, MAIN_CLASS: 'app-page wide-page guide', CONTENT: fragment('kubernetes') }),
    'source.html': fill(pageTemplate, { META: meta('source.html'), HEAD: header, MAIN_CLASS: 'app-page wide-page guide', CONTENT: fragment('source') }),
    '404.html': fill(pageTemplate, { META: meta('404.html'), HEAD: header, MAIN_CLASS: 'app-page', CONTENT: fragment('404') }),
};

// files the /docker page tells people to download: the Compose file with the published image, and the instructions
// for their AI tools (the same text the Windows setup writes, the "offline" hint pointing at Docker)
const dockerFiles = {
    'docker-compose.yml': readFileSync(join(root, 'docker', 'compose.yml'), 'utf8')
        .replace('${PROMPTBACKUP_IMAGE:-promptbackup:latest}', `\${PROMPTBACKUP_IMAGE:-${DOCKER_IMAGE}:latest}`),
    'claude-instructions.md': '\n' + readFileSync(join(root, 'integrations', 'claude-code', 'CLAUDE.md'), 'utf8')
        .replace(/\(the Windows service `PromptBackup`, or\s+`mvn spring-boot:run` in prompt-store\)/,
            '(with Docker, start it with `docker compose up -d` in its folder; on Kubernetes, check the `promptbackup`\n'
            + '  deployment)'),
    // GitHub Copilot's (the pages send only Copilot users here): the Copilot copy, which is the text the setup writes
    // for Copilot (IntegrationsTest keeps the two the same) and asks backup_prompt for the source copilot-mcp, under
    // the setup's heading; the generic mcp/copilot-instructions-template.md names no source and is for other AI tools
    'copilot-instructions.md': '\n' + readFileSync(join(root, 'integrations', 'copilot', '.github', 'copilot-instructions.md'),
        'utf8').replace(/^# [^\n]*\n/, '# Prompt Backup (MCP server `prompt-backup`)\n'),
    // /kubernetes: the manifest with the newest published image (the file in the repository says :latest)
    'kubernetes.yaml': pinImage(readFileSync(join(root, 'k8s', 'kubernetes.yaml'), 'utf8')),
};
function pinImage(manifest) {
    const latest = 'image: connctedkart/promptbackup:latest';
    if (!manifest.includes(latest)) throw new Error(`k8s/kubernetes.yaml no longer has "${latest}"`);
    return manifest.replace(latest, `image: ${DOCKER_IMAGE}:${DOCKER_VERSION}`);
}
for (const [name, text] of Object.entries(dockerFiles)) writeFileSync(join(dist, name), text);
if (DOCKER_VERSION !== version) {
    warnings.push(`the setup is ${version} but /kubernetes offers image ${DOCKER_VERSION}: push the image, then raise DOCKER_VERSION`);
}
if (DOCKER_IMAGE.startsWith('[')) warnings.push('DOCKER_IMAGE in build.mjs is not set yet: /docker and docker-compose.yml show [DOCKER IMAGE]');
for (const [name, html] of Object.entries(pages)) {
    const left = [...new Set(html.match(/\[[A-Z][A-Z ]{2,}\]/g) ?? [])];
    if (left.length) warnings.push(`${name} still shows ${left.join(', ')}`);
    writeFileSync(join(dist, name), html);
}
for (const [name, text] of Object.entries(searchEngineFiles(pages, SITE))) writeFileSync(join(dist, name), text);

// the Microsoft Store's versions are plain files under /releases/ (each pinned to the SHA-256 the Store was given)
const storeFiles = storeReleaseFiles(STORE_RELEASES, join(root, 'installer', 'dist'),
    path => (existsSync(path) ? createHash('sha256').update(readFileSync(path)).digest('hex') : null));
for (const file of storeFiles) {
    mkdirSync(join(dist, STORE_FOLDER), { recursive: true });
    copyFileSync(file.from, join(dist, file.to));
}

// any other setup must only ever be reachable through the short-lived links the api function makes
const storePaths = new Set(storeFiles.map(file => file.to));
const leaked = readdirSync(dist, { recursive: true }).map(f => f.replaceAll('\\', '/'))
    .filter(f => /\.(exe|msi|zip)$/i.test(f) && !storePaths.has(f));
if (leaked.length) throw new Error(`dist must not contain downloads: ${leaked.join(', ')}`);

writeFileSync(join(here, 'functions', 'release.json'), `${JSON.stringify(release, null, 2)}\n`);

console.log(`Website built in ${dist}${args.emulators ? ' (for the Firebase emulators)' : ` for ${firebaseConfig.projectId}`}`);
console.log(`  setup: ${fileName} (${values.SIZE_MB} MB, SHA-256 ${sha256}); upload it to Cloud Storage as releases/${fileName}`);
for (const file of storeFiles) console.log(`  Microsoft Store: ${file.version} at ${SITE}/${file.to}`);
for (const w of warnings) console.warn(`  warning: ${w}`);
