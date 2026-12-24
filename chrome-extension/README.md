# PromptBackup Notes — Chrome extension

Save AI answers from **ChatGPT, Gemini, Claude.ai, Microsoft Copilot and Perplexity** — or any selected text on any
page — as notes in your PromptBackup: on this computer (http://localhost:18080, the default), for the Kubernetes /
Docker setup on your local network (such as http://192.168.1.43:31880), or in your PromptBackup Cloud account
(https://app.promptbackups.com, with a token from your account page).

## Install (unpacked)

1. Make sure PromptBackup is running (the Windows service, or `java -jar target/prompt-store-<version>.war`).
2. Chrome → `chrome://extensions` → switch on **Developer mode** → **Load unpacked** → choose this
   `chrome-extension` folder.
3. The extension ID must be **`bikfggepdmcoblpnncjjgjbamaagihen`** (pinned by the `key` in `manifest.json`); the
   server only accepts calls from that ID (`promptstore.allowed-origins`).
4. Pin the teal icon, open it, check it says **Connected**, and set your default workspace / notebook / tags.
5. PromptBackup on another computer of your network (Kubernetes, Docker): enter its address under **Server** and click
   **Save settings**; Chrome asks once to let the extension reach that address. A copy for such a setup can also carry
   an `install-config.json` with `{"serverUrl": "http://192.168.1.43:31880"}`, which then is its default. The
   Windows setup writes `localhost` there, so a local installation always talks to this computer.

## Use

- **Save note** button under every AI answer → choose workspace, notebook (default `General`), optional title and
  tags → **Save note**. The answer is stored as Markdown (code blocks, tables, lists kept); your question becomes the
  note's *source prompt* (untick to leave it out); the title is derived from the question when empty.
- **Everything in the answer comes along:**
  - *Images, videos and audio* — copies are stored in PromptBackup (`/api/attachments`) and shown inside the note, so
    they still work when the AI site's links expire. So are *charts* drawn on a canvas and *diagrams* drawn as SVG
    (saved as PNG / SVG). The panel says how many it found; if one cannot be copied (the site refuses, larger than
    100 MB) it stays a link to the original and the confirmation says so.
  - *Embedded players* (YouTube, Vimeo, …) become links to their page.
  - *References* — links in the answer stay links; citation chips are kept as links, and sources shown next to the
    answer (e.g. Perplexity's sources) are added at the end under **Sources**.
  - Icons, avatars and buttons ("Copy", "Retry") are left out; emoji images keep their emoji.
- **Right-click selected text** on any page → **Save selection to PromptBackup**: saved to the default workspace and
  notebook with a `Source: [page](url)` line. A Chrome notification confirms it.
- Notes show up in PromptBackup under **My Notes** with source `chatgpt-web`, `gemini-web`, … and the site as a tag.

## Insert a prompt from your library

**Insert prompt**, beside the chat box (or **Alt+Shift+L**; change it at `chrome://extensions/shortcuts`), opens your
PromptBackup prompt library: search it (starred prompts first), pick one, fill in its `{{fields}}` and press
**Insert**. The text is put into the chat box after what you have typed there, **unsent**, and counted as a use; if the
chat box does not let it go there, **Copy the prompt** is offered instead. Tab moves round the panel and Escape closes
it. The library is asked for only when you open the panel; the panel is in a closed Shadow DOM, so the AI page does not
see your library.

## How it works / privacy

- Nothing is sent without your click. Only the background worker talks to the server, and only to one on this computer
  (`localhost`, `127.0.0.1`, `[::1]`), on your local network (192.168.x.x, 10.x.x.x, 172.16-31.x.x, or a `.local` /
  `.lan` / `.home.arpa` name), or PromptBackup Cloud (`https://app.promptbackups.com`, which Chrome asks you about
  first), never to another server on the internet; the page scripts of the AI sites never see your workspaces (the save
  panel lives in a closed Shadow DOM).
- Media copies: files the AI page holds itself (`blob:`/`data:` URLs, same-site files) are read by the page script and
  passed to the worker in chunks. Images and videos from other sites are downloaded by the worker:
  - **Default:** only files a site shares with any page (CORS, no cookies) are copied; the rest stay links. The save
    message says how to change that.
  - **With "Copy files from other sites" switched on in the toolbar popup:** Chrome asks once for the optional
    `https://*/*` access, and files are downloaded with your own access to them (sign-in cookies included). The access
    is used only for the files of the answer you are saving, when you click **Save note**. Switching it off gives the
    access back.
- Permissions: `contextMenus` (right-click), `storage` (settings), `notifications` (confirmation); host access to
  `localhost` (PromptBackup). Optional, on request: `https://*/*` (media copies from other sites) and the one site of a
  PromptBackup server on your network, asked for when you save its address (`http://*/*` is declared for that).
- After updating to 1.2, press **Reload** on `chrome://extensions` and refresh the AI tabs. Then open the popup: if
  "Copy files from other sites" is off, switch it on to keep copying those files as 1.1 did.
- The AI sites change their HTML from time to time. If the **Save note** button disappears on a site, right-click
  saving still works; the popup shows how many answers it recognised on the current page. Selectors live in
  `content/adapters.js`.

## Develop / test

```bash
node --test chrome-extension/test/*.test.mjs   # notes, settings, media, prompts
```

`test/fixtures/*.html` load the real content scripts with a stubbed `chrome` API (open one in Chrome and click
**Save note**; `window.__pbMessages` shows what would be sent). `media.html` has every kind of media and reference;
serve the repository over http first (`python -m http.server 18555` in the repo root, then
`http://127.0.0.1:18555/chrome-extension/test/fixtures/media.html`) — `window.__pbUploads` lists the copies made. Vendored: Turndown 7.2.5 and turndown-plugin-gfm
1.0.2 (MIT, see `vendor/*.LICENSE`). After editing files, press **Reload** on `chrome://extensions`.
