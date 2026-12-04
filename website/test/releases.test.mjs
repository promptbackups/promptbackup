// The fixed download links the Microsoft Store installs from (releases.mjs; no emulator needed).
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { storeReleaseFiles } from '../releases.mjs';

const DIR = join('C:', 'repo', 'installer', 'dist');
const A = 'a'.repeat(64);
const B = 'B'.repeat(64);
const setup = version => join(DIR, `PromptBackup-Setup-${version}.exe`);
/** the SHA-256 of each file that exists (path → hex), as build.mjs would read it */
const disk = files => path => files[path] ?? null;

describe('Microsoft Store setups (fixed links under /releases/)', () => {
    it('no Store version: nothing is published', () => {
        assert.deepEqual(storeReleaseFiles({}, DIR, disk({})), []);
    });

    it('each Store version is published under its own name, oldest first, the SHA-256 in any letter case', () => {
        const got = storeReleaseFiles({ '1.10.0': B, '1.9.0': A }, DIR, disk({
            [setup('1.9.0')]: A.toUpperCase(),
            [setup('1.10.0')]: B.toLowerCase(),
        }));
        assert.deepEqual(got, [
            { version: '1.9.0', file: 'PromptBackup-Setup-1.9.0.exe', from: setup('1.9.0'), to: 'releases/PromptBackup-Setup-1.9.0.exe' },
            { version: '1.10.0', file: 'PromptBackup-Setup-1.10.0.exe', from: setup('1.10.0'), to: 'releases/PromptBackup-Setup-1.10.0.exe' },
        ]);
    });

    it('a Store version without its setup file stops the build', () => {
        assert.throws(() => storeReleaseFiles({ '1.9.0': A }, DIR, disk({})), /1\.9\.0.*PromptBackup-Setup-1\.9\.0\.exe.*missing/);
    });

    it('a setup that changed since it went to the Store stops the build: the Store checks the file it was given', () => {
        assert.throws(() => storeReleaseFiles({ '1.9.0': A }, DIR, disk({ [setup('1.9.0')]: B })),
            /changed since it went to the Microsoft Store.*must never change/);
    });

    it('a malformed version or SHA-256 stops the build', () => {
        assert.throws(() => storeReleaseFiles({ 'v1.9': A }, DIR, disk({})), /not a version: "v1\.9"/);
        assert.throws(() => storeReleaseFiles({ '1.9.0': 'abc' }, DIR, disk({ [setup('1.9.0')]: A })), /"abc" is not a SHA-256/);
    });
});
