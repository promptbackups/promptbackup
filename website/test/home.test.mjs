// The home page: the Chrome extension has its own section near the top, and a redesign loses none of the page's
// features, answers, links or promises. The style sheet and the page must also keep to the site's own content policy
// (no inline styles or scripts, nothing from other sites).
import assert from 'node:assert/strict';
import { readFileSync, statSync } from 'node:fs';
import { describe, it } from 'node:test';

const read = path => readFileSync(new URL(path, import.meta.url), 'utf8').replace(/\r\n/g, '\n');
const HOME = read('../src/index.html');
const MAIN = HOME.slice(HOME.indexOf('<main'), HOME.indexOf('</main>'));
const text = html => html.replace(/<svg[\s\S]*?<\/svg>/g, '').replace(/<[^>]+>/g, '').replace(/&amp;/g, '&').replace(/\s+/g, ' ').trim();
const section = id => {
    const start = MAIN.indexOf(`id="${id}"`);
    assert.ok(start >= 0, `a section with id="${id}"`);
    return MAIN.slice(start, MAIN.indexOf('</section>', start));
};

describe('the Chrome extension on the home page', () => {
    it('comes right after the hero, and the hero links to it', () => {
        const ids = [...MAIN.matchAll(/<section\b[^>]*\bid="([^"]+)"/g)].map(m => m[1]);
        assert.equal(ids[0], 'chrome');
        assert.match(MAIN.slice(0, MAIN.indexOf('id="chrome"')), /<a [^>]*href="#chrome"/);
    });

    it('names every chat site it works with, and says what it does', () => {
        const words = text(section('chrome'));
        for (const site of ['ChatGPT', 'Gemini', 'Claude', 'Microsoft Copilot', 'Perplexity', 'Microsoft Edge', 'Save note']) {
            assert.ok(words.includes(site), site);
        }
        const manifest = JSON.parse(read('../../chrome-extension/manifest.json'));
        const key = Object.values(manifest.commands).map(command => command.suggested_key?.default).find(Boolean);
        assert.ok(words.includes(key), `the shortcut ${key}`);
    });

    it('takes its install steps from the build, which links the Chrome Web Store once it is there', () => {
        assert.match(section('chrome'), /\{\{CHROME_STEP\}\}/);
    });
});

describe('the video on the home page', () => {
    const video = MAIN.match(/<video\b[\s\S]*?<\/video>/)[0];

    it('stands under the hero, has a name, and loads nothing until somebody plays it', () => {
        assert.ok(MAIN.indexOf('<video') < MAIN.indexOf('id="chrome"'));
        assert.match(video, /^<video controls preload="none" playsinline/);
        assert.doesNotMatch(video, /autoplay/);
        assert.match(video, /aria-labelledby="video"/);
        assert.match(MAIN, /<h2 id="video">/);
    });

    it('comes from this site with its poster and captions, small enough for a page', () => {
        for (const path of [...video.matchAll(/(?:src|poster|href)="([^"]+)"/g)].map(m => m[1])) {
            assert.match(path, /^\/assets\//);
            assert.ok(statSync(new URL(`../src${path}`, import.meta.url)).size < 7_000_000, path);
        }
        assert.match(read('../build.mjs'), /"media-src 'self'"/); // or the browser refuses to play it
        const captions = read('../src/assets/promo-captions.vtt');
        assert.match(captions, /^WEBVTT\n/);
        assert.match(captions, /Claude Code, GitHub Copilot, ChatGPT/);
    });
});

describe('nothing got lost', () => {
    it('every feature is listed once', () => {
        const features = ['Search', 'Filters', 'Calendar', 'Highlights', 'Recently deleted', 'Move chats', 'Compare answers',
            "What's inside", 'Select all', 'Your year', 'Quick actions', 'Dark theme', 'Math', 'Saved searches',
            'Code library', 'Prompt library', 'Continue in a new chat', 'Keys and passwords', 'Answers', 'Export',
            'Past chats', 'Stars', 'Related', 'Threads', 'Find in a conversation', 'Conversations', 'Read on one page',
            'Chapters', 'Reminders', 'Pick up where you left off', 'Tidy up with your AI tool', 'Notes', 'Backups',
            'Works with', 'Runs on'];
        const listed = [...section('specs').matchAll(/<(?:dt|h3)\b[^>]*>([\s\S]*?)<\/(?:dt|h3)>/g)].map(m => text(m[1]));
        for (const feature of features) assert.equal(listed.filter(name => name === feature).length, 1, feature);
    });

    it('eleven questions, the download check and the links stay', () => {
        assert.equal(section('faq').match(/<details>/g).length, 11);
        for (const part of ['{{SHA256}}', '{{FILE_NAME}}', '{{VERSION}}', '{{SIZE_MB}}', 'href="/download"', 'href="/docker"',
            'href="/kubernetes"', 'href="/source"', 'href="/privacy"', 'href="/license"', 'href="/ideas"', '127.0.0.1',
            'http://localhost:18080', 'Sync to cloud']) {
            assert.ok(MAIN.includes(part), part);
        }
    });
});

describe('the page keeps to the content policy', () => {
    it('no inline styles or scripts, and no pictures from other sites', () => {
        assert.doesNotMatch(HOME, /\sstyle="|<style|<script|\son[a-z]+="/);
        for (const [, src] of HOME.matchAll(/<img\b[^>]*\bsrc="([^"]+)"/g)) assert.match(src, /^\/assets\//);
        for (const css of ['../src/styles.css', '../src/home.css']) assert.doesNotMatch(read(css), /url\(["']?(?!["']?(?:assets\/|data:))/);
    });

    it('one h1, and headings that skip no level', () => {
        const levels = [...MAIN.matchAll(/<h([1-6])\b/g)].map(m => Number(m[1]));
        assert.equal(levels.filter(level => level === 1).length, 1);
        levels.reduce((before, level) => { assert.ok(level <= before + 1, `h${before} then h${level}`); return level; }, 0);
    });
});
