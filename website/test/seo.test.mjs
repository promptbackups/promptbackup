// sitemap.xml and robots.txt, made from the built pages (no emulator needed).
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { faqData, headTags, jsonLd, searchEngineFiles, seoProblems } from '../seo.mjs';

const SITE = 'https://promptbackups.com';
const page = (head = '') => `<!doctype html><html><head>${head}</head><body></body></html>`;
const NOINDEX = '<meta name="robots" content="noindex">';

describe('sitemap.xml and robots.txt', () => {
    it('lists every public page by its clean address, the home page as /', () => {
        const { 'sitemap.xml': sitemap } = searchEngineFiles({
            'index.html': page(), 'download.html': page(), 'privacy.html': page(),
        }, SITE);
        assert.match(sitemap, /^<\?xml version="1\.0" encoding="UTF-8"\?>\n<urlset xmlns="http:\/\/www\.sitemaps\.org\/schemas\/sitemap\/0\.9">\n/);
        assert.deepEqual([...sitemap.matchAll(/<loc>([^<]+)<\/loc>/g)].map(m => m[1]),
            [`${SITE}/`, `${SITE}/download`, `${SITE}/privacy`]);
        assert.ok(sitemap.endsWith('</urlset>\n'));
    });

    it('leaves out pages that ask not to be indexed, and the not-found page', () => {
        const { 'sitemap.xml': sitemap } = searchEngineFiles({
            'index.html': page(),
            'signin.html': page(NOINDEX),
            'admin.html': page('<meta name="robots" content="noindex, nofollow">'),
            '404.html': page(),
        }, SITE);
        assert.deepEqual([...sitemap.matchAll(/<loc>([^<]+)<\/loc>/g)].map(m => m[1]), [`${SITE}/`]);
    });

    it('robots.txt lets crawlers read the pages and the ideas board, keeps them off the rest of the API and the Store setups, and names the sitemap', () => {
        const { 'robots.txt': robots } = searchEngineFiles({ 'index.html': page() }, SITE);
        assert.equal(robots, `User-agent: *\nAllow: /api/ideas\nDisallow: /api/\nDisallow: /releases/\n\nSitemap: ${SITE}/sitemap.xml\n`);
    });
});

describe('page head tags', () => {
    const ideas = { site: SITE, path: '/ideas', title: 'Ideas & feature requests', description: 'Vote for "the" <next> feature.' };

    it('a public page gets its title, description, canonical address and link-preview tags', () => {
        const head = headTags(ideas);
        assert.match(head, /<title>Ideas &amp; feature requests<\/title>/);
        assert.match(head, /<meta name="description" content="Vote for &quot;the&quot; &lt;next&gt; feature\.">/);
        assert.match(head, /<link rel="canonical" href="https:\/\/promptbackups\.com\/ideas">/);
        assert.match(head, /<meta property="og:url" content="https:\/\/promptbackups\.com\/ideas">/);
        assert.match(head, /<meta property="og:title" content="Ideas &amp; feature requests">/);
        assert.match(head, /<meta property="og:description" content="Vote for &quot;the&quot; &lt;next&gt; feature\.">/);
        assert.match(head, /<meta property="og:image" content="https:\/\/promptbackups\.com\/assets\/social-card\.png">/);
        assert.match(head, /<meta property="og:image:width" content="1200">/);
        assert.match(head, /<meta property="og:site_name" content="PromptBackup">/);
        assert.match(head, /<meta name="twitter:card" content="summary_large_image">/);
        assert.doesNotMatch(head, /noindex/);
    });

    it('the home page is the site address itself', () => {
        assert.match(headTags({ ...ideas, path: '/' }), /<link rel="canonical" href="https:\/\/promptbackups\.com\/">/);
    });

    it('a page kept out of search gets noindex and no canonical or preview tags', () => {
        const head = headTags({ ...ideas, index: false });
        assert.match(head, /<meta name="robots" content="noindex">/);
        assert.match(head, /<title>/);
        assert.doesNotMatch(head, /canonical|og:|twitter:/);
    });

    it('reports public pages without a description, and titles or descriptions used twice', () => {
        assert.deepEqual(seoProblems([
            { path: '/', title: 'Home', description: 'One' },
            { path: '/ideas', title: 'Ideas', description: '' },
            { path: '/contact', title: 'Home', description: 'One' },
            { path: '/signin', title: 'Sign in', index: false },
        ]), [
            '/ideas has no description',
            '/contact has the same title as /',
            '/contact has the same description as /',
        ]);
    });
});

describe('structured data', () => {
    it('makes the FAQ data from the questions on the page, as plain text', () => {
        const html = `<section id="faq"><details><summary>Is it   free?</summary><p>Yes. See the
            <a href="/license">license</a> &amp; more.</p></details>
            <details><summary>Mac?</summary><p>Not yet.</p><p>Vote for it on the <a href="/ideas">board</a>.</p></details></section>`;
        assert.deepEqual(faqData(html), {
            '@context': 'https://schema.org',
            '@type': 'FAQPage',
            mainEntity: [
                { '@type': 'Question', name: 'Is it free?', acceptedAnswer: { '@type': 'Answer', text: 'Yes. See the license & more.' } },
                { '@type': 'Question', name: 'Mac?', acceptedAnswer: { '@type': 'Answer', text: 'Not yet. Vote for it on the board.' } },
            ],
        });
    });

    it('writes JSON-LD that cannot end its script element early', () => {
        const tag = jsonLd({ name: 'a</script><b>' });
        assert.equal(tag, '<script type="application/ld+json">{"name":"a\\u003c/script>\\u003cb>"}</script>');
    });
});
