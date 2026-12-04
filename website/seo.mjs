// Search engines and link previews, made from the built pages so they always match the site.
//
// - Every page is in the sitemap unless it asks not to be indexed (<meta name="robots" content="noindex...">: sign-in,
//   account, admin, download) or is the not-found page (served with status 404).
// - robots.txt blocks only the API, except /api/ideas: the ideas board loads its ideas from there, and a crawler that
//   renders the page needs it. It also blocks /releases/: the setups the Microsoft Store installs from (releases.mjs). Pages that shouldn't show up in search say so with their noindex tag instead: a
//   crawler that robots.txt keeps out never reads that tag, so a blocked page could still be listed by its address.
// - headTags: each page's title and description, its canonical address (the same pages are also served on
//   promptbackups.web.app and www.promptbackups.com), and Open Graph / Twitter tags for link previews.
// - faqData / jsonLd: structured data (schema.org) for the home page.

const SOCIAL_CARD = { path: '/assets/social-card.png', width: 1200, height: 630, alt: 'PromptBackup: never lose an AI answer again' };
const escapeAttr = text => String(text).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const indent = tags => tags.map(t => `    ${t}`).join('\n');

/**
 * The head tags of one page.
 * @param {{site: string, path: string, title: string, description?: string, index?: boolean}} page
 */
export function headTags({ site, path, title, description, index = true }) {
    const tags = [`<title>${escapeAttr(title)}</title>`];
    if (description) tags.push(`<meta name="description" content="${escapeAttr(description)}">`);
    if (!index) return indent([...tags, '<meta name="robots" content="noindex">']);
    const url = `${site}${path}`;
    tags.push(
        `<link rel="canonical" href="${escapeAttr(url)}">`,
        '<meta property="og:type" content="website">',
        '<meta property="og:site_name" content="PromptBackup">',
        `<meta property="og:url" content="${escapeAttr(url)}">`,
        `<meta property="og:title" content="${escapeAttr(title)}">`,
        ...(description ? [`<meta property="og:description" content="${escapeAttr(description)}">`] : []),
        `<meta property="og:image" content="${escapeAttr(site + SOCIAL_CARD.path)}">`,
        `<meta property="og:image:width" content="${SOCIAL_CARD.width}">`,
        `<meta property="og:image:height" content="${SOCIAL_CARD.height}">`,
        `<meta property="og:image:alt" content="${escapeAttr(SOCIAL_CARD.alt)}">`,
        '<meta name="twitter:card" content="summary_large_image">',
    );
    return indent(tags);
}

/** Public pages without a description, and titles or descriptions that two public pages share. */
export function seoProblems(pages) {
    const problems = [];
    const seen = { title: new Map(), description: new Map() };
    for (const page of pages.filter(p => p.index !== false)) {
        if (!page.description) problems.push(`${page.path} has no description`);
        for (const key of ['title', 'description']) {
            if (!page[key]) continue;
            const first = seen[key].get(page[key]);
            if (first) problems.push(`${page.path} has the same ${key} as ${first}`);
            else seen[key].set(page[key], page.path);
        }
    }
    return problems;
}

const ENTITIES = { amp: '&', lt: '<', gt: '>', quot: '"', '#39': "'", nbsp: ' ' };
// the end of a paragraph or line is a space; inline tags (links, code) just go, so no space lands before punctuation
const plainText = html => html.replace(/<\/(p|li|h\d)>|<br\s*\/?>/gi, ' ').replace(/<[^>]+>/g, '')
    .replace(/&(amp|lt|gt|quot|#39|nbsp);/g, (_, e) => ENTITIES[e])
    .replace(/\s+/g, ' ').trim();

/** schema.org FAQPage from the page's <details><summary>question</summary><p>answer</p>...</details> blocks. */
export function faqData(html) {
    const mainEntity = [...html.matchAll(/<details>\s*<summary>([\s\S]*?)<\/summary>([\s\S]*?)<\/details>/g)].map(([, q, a]) => ({
        '@type': 'Question',
        name: plainText(q),
        acceptedAnswer: { '@type': 'Answer', text: plainText(a) },
    }));
    return { '@context': 'https://schema.org', '@type': 'FAQPage', mainEntity };
}

/** A JSON-LD script element; "<" is escaped, so no text inside can close the element. */
export const jsonLd = data => `<script type="application/ld+json">${JSON.stringify(data).replace(/</g, '\\u003c')}</script>`;

const NOINDEX = /<meta\s+name="robots"\s+content="[^"]*\bnoindex\b/i;

/**
 * @param {Record<string, string>} pages file name in dist (index.html, download.html, …) → its HTML
 * @param {string} site the site's address, without a trailing slash (https://promptbackups.com)
 * @returns {{'sitemap.xml': string, 'robots.txt': string}}
 */
export function searchEngineFiles(pages, site) {
    const urls = Object.entries(pages)
        .filter(([name, html]) => name.endsWith('.html') && name !== '404.html' && !NOINDEX.test(html))
        .map(([name]) => (name === 'index.html' ? `${site}/` : `${site}/${name.replace(/\.html$/, '')}`));
    return {
        'sitemap.xml': '<?xml version="1.0" encoding="UTF-8"?>\n'
            + '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
            + urls.map(url => `  <url><loc>${url}</loc></url>\n`).join('')
            + '</urlset>\n',
        'robots.txt': `User-agent: *\nAllow: /api/ideas\nDisallow: /api/\nDisallow: /releases/\n\nSitemap: ${site}/sitemap.xml\n`,
    };
}
