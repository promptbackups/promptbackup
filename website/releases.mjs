// The setups the Microsoft Store installs from (docs/store/microsoft-store.md).
//
// The Store (policy 10.2.9) needs a fixed HTTPS link per version whose file never changes, so build.mjs copies each
// version in STORE_RELEASES into dist/releases/ and Firebase Hosting serves it as a plain file. Every other setup stays
// reachable only through the api function's short-lived links (/download). Each Store version is pinned to the
// SHA-256 of the file the Store was given: a different file under the same name stops the build, because the Store
// would refuse it.
import { join } from 'node:path';

export const STORE_FOLDER = 'releases';
const VERSION = /^\d+\.\d+\.\d+$/;
const SHA256 = /^[0-9a-f]{64}$/i;

/**
 * @param {Record<string, string>} pinned version → SHA-256 (hex) of the setup the Store was given
 * @param {string} setupDir the folder with the PromptBackup-Setup-<version>.exe files (installer/dist)
 * @param {(path: string) => string | null} sha256Of the SHA-256 (hex) of the file at path, null when there is none
 * @returns {{version: string, file: string, from: string, to: string}[]} oldest version first; to = the path in dist
 */
export function storeReleaseFiles(pinned, setupDir, sha256Of) {
    return Object.entries(pinned)
        .map(([version, sha256]) => {
            if (!VERSION.test(version)) throw new Error(`STORE_RELEASES: not a version: "${version}" (like 1.9.0)`);
            if (!SHA256.test(sha256 ?? '')) throw new Error(`STORE_RELEASES ${version}: "${sha256}" is not a SHA-256`);
            const file = `PromptBackup-Setup-${version}.exe`;
            const from = join(setupDir, file);
            const actual = sha256Of(from);
            if (actual == null) {
                throw new Error(`STORE_RELEASES ${version}: ${from} is missing (the Microsoft Store installs it from /${STORE_FOLDER}/${file})`);
            }
            if (actual.toUpperCase() !== sha256.toUpperCase()) {
                throw new Error(`STORE_RELEASES ${version}: ${file} changed since it went to the Microsoft Store (SHA-256 `
                    + `${actual.toUpperCase()}, the Store has ${sha256.toUpperCase()}). A Store version's file must never `
                    + 'change: build a new version instead');
            }
            return { version, file, from, to: `${STORE_FOLDER}/${file}` };
        })
        .sort((a, b) => compareVersions(a.version, b.version));
}

function compareVersions(a, b) {
    const x = a.split('.').map(Number);
    const y = b.split('.').map(Number);
    for (let i = 0; i < x.length; i++) {
        if (x[i] !== y[i]) return x[i] - y[i];
    }
    return 0;
}
