// The website shows how to run PromptBackup from its source code as a Spring Boot app (/source): for macOS, Linux and
// PCs where Smart App Control blocks the unsigned setup. Reached from the Smart App Control answer, the Mac and Linux
// answer and every page's footer.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

const path = name => new URL(`../src/${name}`, import.meta.url);
const read = name => readFileSync(path(name), 'utf8');
const page = existsSync(path('pages/source.html')) ? read('pages/source.html') : '';
const text = page.replace(/\s+/g, ' '); // as a browser shows it: line breaks are spaces

/** The answer whose question starts with the given words, as html. */
const answer = (html, question) => new RegExp(`<summary>${question}[\\s\\S]*?</details>`).exec(html)?.[0] ?? '';

describe('run PromptBackup from its source code', () => {
    it('the page gives every step, from the database to the browser extension', () => {
        for (const step of [
            'git clone https://github.com/promptbackups/promptbackup',
            'postgres:17-alpine',
            "Set-Content .env 'DB_PASSWORD=",
            "echo 'DB_PASSWORD=",
            '.\\mvnw.cmd spring-boot:run',
            './mvnw spring-boot:run',
            'setup integrations',
            'http://localhost:18080',
            'Load unpacked',
        ]) assert.ok(text.includes(step), `missing: ${step}`);
    });

    it('the database command uses the Alpine PostgreSQL image, which still knows old time zone names such as Asia/Calcutta', () => {
        const commands = [...page.matchAll(/docker run [^<]*/g)].map(([command]) => command.trim());
        assert.ok(commands.length > 0, 'no docker run command');
        for (const command of commands) assert.match(command, / postgres:17-alpine$/, command);
    });

    it('the Smart App Control answer and the Mac and Linux answer link to it', () => {
        const home = read('index.html');
        assert.match(answer(home, 'The setup stops with'), /href="\/source"/);
        assert.match(answer(home, 'Is there a Mac or Linux version'), /href="\/source"/);
    });

    for (const template of ['index.html', 'page.html']) {
        it(`${template}: the footer links to it`, () => {
            const footer = /<footer[\s\S]*?<\/footer>/.exec(read(template))?.[0] ?? '';
            assert.match(footer, /<a href="\/source">Run from source<\/a>/);
        });
    }
});
