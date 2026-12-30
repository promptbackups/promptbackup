# Everything PromptBackup does

Back to the [README](../README.md).

- **UI** — http://localhost:18080 (search, filters, saved searches, a code library of every code block in the answers,
  the **Prompt library** (the prompts you reuse, with `{{fields}}` to fill in and copy, each also a slash command in
  AI tools: search them, pick by tag or **Starred**, sort by name, most used, recently used or recently added; a copy, a
  **Use** and each run of its slash command count as a use, on this PC only; tags, stars and uses go with backups: a
  restore leaves out a prompt whose slash command is already there, and those beyond the library's 200 prompts, and
  says how many of each; **Import** adds prompts from a CSV or JSON file after a preview, and
  **Export** saves the prompts shown as one; in the Chrome extension, **Insert prompt** puts a prompt into an AI site's
  chat box, unsent),
  **Continue in new chat** (an answer's whole conversation, or the selected answers or notes, as one message to paste
  into a new chat in any AI tool: pick the questions, shorten long answers, add your next message; the decisions, open
  questions and dead ends you marked in the conversation go along word for word, also from the questions left out, so a
  long conversation can carry on from its last few questions, what was settled and what not to try again; or select
  words in an open chat and choose **Ask about this**, or press `A`, to ask about just that part: it comes quoted after
  the conversation up to it, with your question, and Back or Copy takes you back to it),
  **Keys and passwords** (API keys, tokens, private keys and passwords pasted into your chats, found on this PC and
  blanked out on request: the value becomes a note like `[OpenAI API key removed]`; or marked "not a secret", with Undo),
  **Highlights** (select words in an open chat and choose Highlight, or press `H`; add a note to say why; **Highlights**
  in the sidebar lists them all, newest first, searchable, each one click from its chat; **Save as note** over the list
  gathers every highlight it finds into one note, chat by chat in the order they were asked, each passage word for word
  with its note and a link that opens its chat at that passage; the chat itself never changes),
  **Decisions, open questions and dead ends** (mark a passage as a **Decision**, `D`, an **Open question**, `O`, or a
  **Dead end**, `X`, for what was tried or ruled out, from the same bar, or later under **Mark as** in the highlight
  itself: each in its own colour with a sign, ✓, ? or ✕; **Highlights** can keep to one kind or to all three, a
  project's dated record with the chat each came from, in the address too; **Save as note** turns it into one note,
  each passage saying which it is; AI tools read it with `search_highlights` to build on what was decided instead of
  asking again and to stay out of the dead ends, and **Continue in new chat** over the list copies it as one message
  for any other AI tool, each passage word for word with the question it came from; a chat an AI tool finds or reads
  carries what you marked in it, with your notes, so the AI tells the idea you settled on from the one you ruled out,
  even where the chat's own words still argue for it; a decision that was replaced or reversed, an open question that
  was answered or a dead end worth trying again is marked **No longer holds**, **Answered** for a question, in the
  highlight or on its card in **Highlights**: it stays as history, faded, its sign struck through, after what still
  holds; **Continue in new chat** leaves it out, and AI tools get it as history, not to build on),
  **Listen** (**Listen** by an open answer, or `K`: the answer read aloud with a voice on this PC, never an online one,
  so the words never leave it; sentence by sentence, the one being read marked; `K` pauses, a sentence back or on, a
  slider to any place, the speed (0.75× to 2×) and the voice; select words and choose **Listen from here**; code blocks
  are named, not read out; it carries on where you stopped, even after a restart; in **Read on one page**, **Listen**
  (or `K`) reads the whole conversation from the question you are at, or from words you selected: a chapter's name
  where it starts, "Question 3", the question, "Answer" and the answer, then on to the next question, the page
  following along and loading the rest as the reading gets there; what is folded away is passed over (questions set
  aside, and folded answers: with **Questions only** you hear just the questions); the player steps a question back or
  on, and **Play again** starts from the first question),
  **Sections** (**Sections** by an open answer with two headings or more, how many beside it: the parts of a long
  answer, a report or a guide, by its headings, the deeper ones indented; pick one and the answer opens there, its
  heading marked a moment with the keys on it; in **Read on one page**, the outline lists the sections of the answer
  being read under its question, the one being read marked as the page scrolls, and a folded answer opens at the one
  picked),
  **Code blocks** (each one in an answer, a question or a note has a bar with its language, **Copy** and **Save**, which
  stays in view while you scroll through a long block; **Save** keeps the block as a file named as the answer names it,
  such as `docker-compose.yml`, else `code.py`, made on this PC; a copied block leaves out its last line break, so a
  command pasted into a terminal waits for Enter),
  open/edit/delete, bulk delete, **Select all** the results of a search, not only the page on screen (tick **Select
  page**, then **Select all 3,412 results**; up to 10,000 at a time; untick the ones to keep): **Delete**, **Move** or
  **Export** them in one go (a delete asks first and keeps the starred chats unless you untick that),
  **Suggestions** (ask your AI tool to tidy up your chats, e.g. "look through my chats in default and suggest where
  each belongs": with `suggest_change` it suggests moving chats to a workspace, new or not, naming a conversation, or
  deleting chats, each with a reason; and as you work it can suggest marking what you settled, left open or ruled out
  in a chat as a decision, an open question or a dead end, with a note, or that a decision of yours no longer holds, an
  open question was answered or a dead end is worth trying again; nothing changes until you decide: **Suggestions** in
  the sidebar lists them, each with its chats (or marks) to untick, a mark with its words as the chat shows them,
  **Apply** does it as if you had (a delete goes to Recently deleted; starred chats are left out of a delete unless
  ticked; a mark lands on those words in the chat) with Undo, **Dismiss** forgets it; the count updates when you come
  back to the page),
  **Reminders** (**Remind me** in an open chat, or `L`: tomorrow, in a week, in a month or a day you pick; from that
  day on the chat is due: **Reminders** in the sidebar says how many, and the list there shows the due ones first,
  then the ones coming up; each card shows its day, a click on it changes or removes it, and **Done** takes it off,
  with Undo; the box over the list finds a reminder by its words; AI tools set one with `set_reminder`, kept with
  the chats in backups and Recently deleted; everything stays on this PC, nothing is sent anywhere),
  **Checklists** (the to-do lists AI tools write in their answers, lines like `- [ ] step`: tick an item off right in
  the answer, in an open chat or while reading on one page, with a click or `Space`; **Checklists** in the sidebar
  says how many items are left and lists every answer that still has some, the newest first, each item with its box,
  so a plan from last week is not lost in a long chat; **Open answer** opens it at its first item left; **Every
  checklist** shows the finished ones too, a workspace picked shows its own, and the box over the list finds one by
  its words; the answer stays exactly as it was saved: the ticks are kept beside it, a tick goes along with its item
  when the answer is edited, and backups and Recently deleted keep them; an example in a code block is not an item;
  an AI tool connected to PromptBackup can read what is left (`list_checklists`) and tick off what it finished
  (`tick_checklist_item`), and such an item says which tool ticked it and when, until you tick it yourself),
  **Recently deleted** (a deleted chat waits there 30 days: **Undo**, or `Ctrl+Z`, right after deleting, or
  **Restore** it later with its star, tags and highlights; **Restore all** brings back every one its search finds;
  Delete forever and Empty are final),
  **Move** chats to another workspace (**Move selected**, or **Move** in an open chat or `M`, for the chat alone or with
  its whole conversation; the workspaces where similar chats are come first; a chat whose same question and answer are
  already there stays where it is; **Undo**, or `Ctrl+Z`, right after),
  **Archive** a workspace you're done with (the box beside its name in the sidebar, or Quick actions: it moves under
  **Archived** at the end of the list, with **Undo**; nothing in it changes, its chats still turn up in searches, and a
  new chat or note saved to it brings it back; **Restore** puts it back by hand),
  **Workspaces in your own order** (the arrows beside each in the sidebar, `Alt+↑` and `Alt+↓` on one, with `Shift` to
  the top or the bottom, or a drag to its place; a screen reader hears where it went, e.g. "Moved Kafka to 2 of 8"):
  the sidebar and every place that picks a workspace (the names offered under a workspace box, as in Move or a new
  note, and Your year) list them in that order, a new workspace goes to the end, and **Back to A–Z** over the list puts them back by name (with Undo); backups keep the
  order, and a restore never changes one made here,
  **Fold away a section of the sidebar** (click its heading, or `Enter` on it: Pinned, Workspaces, Saved searches,
  Prompt library and My Notes): a folded section shows only its heading and how many it holds, and this PC remembers it,
  **Hide from AI tools** (for a workspace of private chats, such as health questions or a client's work: tick it in
  the workspace's **Edit** (✎ beside its name), or choose it in Quick actions; then Claude Code, GitHub Copilot and
  any other AI tool connected to PromptBackup can't find or read its chats and notes, so none of it goes into what
  they send to their model: their searches leave it out, it isn't in their list of workspaces, and a chat of it asked
  for by its number is "not there"; saving new chats to it still works; here you see everything as before, with an
  eye struck through beside its name and a note over its list; **Let AI tools read it** undoes it; backups keep it,
  and a restore never lets AI tools read what was hidden), and one conversation alone: **Hide from AI tools** in an
  open chat or while reading its conversation on one page hides all of its chats (or the chat alone, or the session
  as it reads) the same way, while the rest of the workspace stays readable, for the game research kept apart from the
  economics work; a chat saved into it later is hidden too, its cards carry the struck-through eye, and Undo or the
  button pressed again lets AI tools read it,
  **Pin for AI tools** (beside it, in an open chat or while reading a conversation on one page: the AI tools
  connected to PromptBackup list that conversation as a resource, so you bring it into a new session in one pick
  instead of copying and pasting: type @ in Claude Code, or use Add Context in VS Code, and choose it by its name;
  they read it as it is then, word for word with what you marked in it, and can read on with get_conversation; for
  the conversation where something was worked out, kept as a standing reference for the project; a chat saved
  into it later is pinned too, its cards carry a pin, Undo or the button pressed again unpins it, a conversation
  hidden from AI tools isn't listed while hidden, and backups and Recently deleted keep it; and a note the same way,
  with **Pin for AI tools** at the end of the line over an open note: a project brief, your team's conventions or how
  you like answers, written once in My Notes and brought into any new session by its title, as it reads then; a note
  in a workspace hidden from AI tools isn't listed while hidden, an edit keeps the pin, and backups keep it),
  **Workspace colours** (**Blue**, **Yellow** or **Red** under **Colour** in a workspace's **Edit**, ✎ beside its
  name: a dot before its name in the sidebar and wherever a card names it, and the edge of its chats, notes, code and
  conversations in every list, so the chats of several projects stand apart at a glance; three, because any two of
  them, and each next to the teal of a workspace without one, stay easy to tell apart in both themes; the name always
  stays beside the colour; backups keep it, and a restore never repaints a colour chosen since),
  **Order of notes** (the select beside the search mode in My Notes: **Last edited first** as before (the best match
  first while searching for words), **Newest first** or **Oldest first** by when a note was written, so editing a
  note no longer moves it, or **By title** with the numbers in titles in number order, Chapter 2 before Chapter 10;
  a notebook keeps the order picked for it, a list of several notebooks has it in its address; notebooks, workspaces
  and conversations by name put the numbers in their names in number order too; backups keep each notebook's order,
  and a restore never changes one chosen since),
  **Read by AI tools** (every time an AI tool connected to PromptBackup searches or reads your chats, notes, marks or
  workspaces, it is listed: when, which tool by the name it gives (Claude Code, GitHub Copilot, Claude Desktop through
  PromptBackup's bridge, …), what it asked, in plain words, which chats and notes it was given, each a click away,
  and which of your marks went along with them ("With what you marked: 1 decision and 1 dead end"); by day, the
  newest first; the box over it finds a read by what was asked or the tool's name; saving and changing
  aren't reads, and a read that was refused gave nothing, so it isn't there; the list stays on this computer, is never
  in a backup, keeps 30 days and can be cleared; in the sidebar once an AI tool read something, and in Quick actions),
  **Tag selected** (tick chats, or **Select all** the results of a search, then **Tag selected**: add tags, several at
  once with commas, or click tags they have to take them off; across workspaces, with **Undo** or `Ctrl+Z`; tags
  changed this way stay as you set them; in **Conversations** each conversation shows its tags, and **Tag** on it
  does the same for every chat of the conversation at once),
  **Manage tags** (under the tag filter, or Quick actions: every tag with how many chats and notes have it, a box to
  find one; **Rename** it everywhere in place, or onto a tag in use to merge the two (asked first); **Delete** it from
  every chat and note (asked first; they stay); a tag filter on screen follows; chats in Recently deleted keep theirs),
  **Compare** answers side by side (an open chat says "Asked 3 times" when its question has other answers: a retry,
  the same question in another AI tool, or asked again later; **Compare answers**, or `C`, puts two of them next to
  each other with the words only one of them has marked, and `N` and `P` go through the differences; **Compare** in the
  list does the same for any two selected chats),
  **Keep beside** (over an open answer, on each answer of **Read on one page**, at the foot of an open note, in Quick
  actions, or `B`): the answer or note in a panel at the right of the popup while the conversation scrolls on the
  left, drawn as the chat draws it (code with its Copy, math, a checklist to tick); its title opens it in full and
  **Copy** copies it as stored; it stays while you go through the conversation or open another one, and another
  **Keep beside** takes its place; drag the line at its edge (or `←` and `→` on it) to make it wider or narrower,
  remembered in this browser; `F6` goes between the panel and the chat, and `Esc` in it closes it, the keys going
  back where they were; in a narrow window it is a sheet over the chat; deleted, it closes and says so; what is kept
  and the width stay in this browser, nothing goes to the server,
  **What's inside** each chat, at the foot of its card (`3 code blocks · Python, SQL`, `2 images`, `1 video`,
  `1 audio clip`, `1 highlight`; a picture or clip in a question shows as a short mark, not its long address), and
  **Contains** in the filters keeps the chats that hold code, images, video, audio or highlights (each with how many
  chats hold it; all picked must match; saved searches keep it),
  **AI tool** in the filters keeps the chats of one AI tool (Claude Code, GitHub Copilot, ChatGPT (imported), ...,
  each with how many chats it saved; the list, Select all, the calendar and saved searches follow it; picking a tool
  in **Your 2026** opens its chats, and every card names its tool the same way),
  **Your 2026** in the sidebar: the year in AI chats, counted on this PC (how many chats and on how many days, the
  longest run of days in a row, the busiest day and month, the hours and days of the week you chat, the AI tools,
  models, workspaces, topics and code languages, your first question of the year and the one you asked most often;
  each number opens the chats behind it; any other year, or one workspace; **Copy summary** copies the numbers, never
  your questions or workspace names; **Make a picture** draws the year as a picture to save or copy and share (made on
  this PC: every day of the year as a square, brighter on busier days, with the year's highs, AI tools and, unless you
  leave them out, topics); all through January it shows the year that just ended),
  **Quick actions** (`Ctrl+K`, `Cmd+K` on a Mac, or the button in the top bar): type a few letters of where to go or
  what to do, then `Enter`: a workspace, a saved search, the **Prompt library** or one of its prompts,
  **Recently deleted**, a filter such as **Last month** or one AI tool, an import, or a button of the open chat such as
  **Star** or **Move** (its own buttons come first, the ones that delete last); when nothing matches, `Enter` searches
  the list for the words,
  **Keyboard shortcuts** (`?` or `Ctrl+/`: every key the app answers to, and where),
  **Find in this conversation** (the box under an open chat's conversation bar, or `/`): words or "phrases" looked for
  in every question and answer of that conversation (or session), however long, ignoring case; the questions that
  have them are listed with the words in their answer, and marked in the open one; `Enter` and `Shift+Enter` open the
  next one and the one before, and the words stay while you read on; `Esc` clears them,
  **Conversation titles** (each conversation keeps its name from ChatGPT, Claude or Claude Code, where the name you
  gave a session comes before the one Claude gave it; cards show it above the question, and the open chat's
  conversation bar says "Kafka retry strategies · 5 of 320"; **Rename** names every chat of the conversation at once;
  importing a history again adds the names to chats imported before, and never undoes a rename),
  **Conversations** (in the sidebar and Quick actions: every conversation once, by its name — a session, or a
  conversation without a name, by its first question — with how many questions, the AI tool, when it went on and how
  many answers are starred; the last used first, the newest, the most questions, by name or **Largest first** (the
  most space first, each with its size, e.g. "2.4 MB · 3 files": its questions and answers plus the images, video
  and audio its chats show, each file once); the box finds a
  conversation by the words of its name or first question, and offers to search the chats when none has them;
  **Open** reads it on one page from its first question, **Last question** from its last one, and a question on its
  own opens as a chat; a workspace picked there shows its own; read on one page, a conversation shows how long it
  has grown: about how many tokens, by the same estimate as Continue in new chat, and how full that leaves an AI tool
  that holds 128K, 200K, 400K or 1M tokens (200K at first, remembered on this PC); from 75% it says it is getting
  long, from 90% that it is nearly full, with **Continue in a new chat** beside it; **Tidy up** lists only the short
  conversations nothing was added to for a while (at most 1, 2, 3 or 5 questions, nothing new for 3, 6 or 12
  months; 2 and 6 at first),
  always leaving out those with a starred answer, pinned ones, and those with a note kept from them, a highlight, a
  checklist item left to do or a reminder: tick some or **Select all**, then **Delete selected** (to Recently deleted,
  with Undo) or **Move selected** to another workspace; nothing is deleted unless you say so),
  **Pin to top** (on a conversation in that list, over an open chat, while reading on one page, or `T`): the
  conversations you keep coming back to are listed under **Pinned** at the top of the sidebar, a new pin on top, and
  come first in **Conversations** whatever its order; one click opens each where you were reading it (else at its
  last question), Quick actions finds them by name, and × takes one off the list (the conversation stays; Undo, or
  `Ctrl+Z`, after pinning); put them in your own order with the arrows beside each (`Alt+↑` and `Alt+↓` on one, with
  `Shift` to the top or the bottom) or by dragging one to its place: the order stays when a chat is saved into one, it
  is renamed or read, and **Newest first** over the list puts them back in the order you pinned them (with Undo),
  **Read on one page** (in an open chat's conversation bar, or `R`): every question and answer of a conversation (or
  session) on one page, in order, with the day over the first question of each day, and beside them its outline:
  every question, numbered, under its day, the one being read marked as the page scrolls; click one, or press `N` and
  `P` for the next and the one before; the box over it (`/`) keeps the questions that have the words typed; a long
  conversation comes in parts as you read on (**Show earlier questions** for the ones before); **Open chat** on any
  question for everything else; each answer folds away under its question (its arrow, or Enter on it), and
  **Questions only** (`Q`) folds them all, each showing its first line and how many words it has, so a long
  conversation reads as its questions; an answer opened by hand stays open, the browser's find opens the answer that
  has the words, and the choice is kept on this PC; **New chapter** on a question (or `C` on the one being read)
  names the topic that starts there: its name stands over that question, the outline lists each chapter over its
  questions with how many it has, **Chapters only** lists the chapters alone (the one being read marked), the box
  over the outline finds a chapter's questions by its name, and **Rename** and **Remove** (with Undo) are by the
  heading; chapters are kept with the chats (backups, Recently deleted) and AI tools see them in `get_conversation`;
  **Split into chapters** (by the outline, for six questions or more) starts a chapter wherever the conversation
  turns to a new topic, named after the word that chapter uses most and the rest hardly does (Docker, Kubernetes),
  then lists the chapters: it is worked out on this PC from the conversation's words alone (no AI, nothing sent),
  leaves a conversation that keeps to one topic as it is, never starts one next to a chapter already there, and
  Undo takes them all away (each can be renamed or removed like any other);
  **Set aside** on a question (or `A` on the one being read) is for a detour, a side question or one needed only
  once: it folds away with its answer under its first line, "Set aside" beside its number and slanted in the outline,
  every time the conversation is read, until **Bring back**; nothing is deleted, search still finds it, it is kept
  with the chat (backups, Recently deleted), and AI tools see it marked in `get_conversation`;
  **Name it** on a question (or `F2` on the one being read, or on its line of the outline; also by the question of
  an open chat) gives it a short name of its own, such as "Report of December 1": the outline and an open chat's list
  of questions show the name in place of its first words, the box over the outline finds it by its name, its heading
  says "Question 4: Report of December 1" (read aloud too) and an open chat takes the name as its title; **Rename**
  changes it and an empty name takes it away; the name is kept with the chat (backups, Recently deleted) and AI tools
  see it in `get_conversation`;
  **Save as note** keeps the best of it: every question listed, ticked to begin with but the ones set aside (**All**,
  **None** or **Starred only** in one go, chapters named over their questions), and the ones ticked go into one note
  in its workspace (at most 500), each under its first line with its place, day, AI tool and a link back to its chat,
  in full when it says more, and its answer word for word; the conversation stays as it is and the new note opens,
  **Dark theme** (follows the computer's light or dark setting; the moon at the right of the top bar, or Quick
  actions, switches to the other one, kept on this PC until switched back; the same teal, with words, lines and focus
  rings as clear as WCAG AA asks; printing stays light),
  **Narrow windows and zoom** (the button at the left of the top bar, or Quick actions, hides the sidebar for a wider
  list, kept on this PC; in a window narrower than 900 px — beside an AI tool, or a page zoomed in — the list takes
  the whole width, the top bar names the place on screen, and the sidebar opens over the page from that button, with
  Close, Escape and a click beside it to close it; picking a place closes it; in a short window the top bar scrolls
  away with the page),
  **Math** (formulas in questions, answers and notes, written the way ChatGPT, Claude and Gemini write them — `\( … \)`,
  `\[ … \]`, `$ … $`, `$$ … $$` — are drawn as math by the browser itself (MathML): fractions, roots, sums with their
  limits, matrices, cases, aligned equations, boxed answers; offline, with no library; a formula it does not read is
  shown as it was written, never garbled; prices and shell variables such as `$5` or `$HOME/$USER` stay text; copying a
  selection gives each formula as its LaTeX between `$` signs; highlights and Compare take a formula whole),
  **Back and Forward** (the browser's Back and Forward, Alt+Left and Alt+Right and a mouse's side buttons go through
  the chats, conversations, notes and lists you opened, as through web pages: Back closes the open chat, comes back
  from a related answer to the chat it was found in, and returns to the place in the sidebar before; a step through
  a conversation is not one more step back; Back first closes a form or a box over the page, asking before unsaved
  words go; the address names the open chat, so a reload or a bookmark opens it again, and a link to a chat in a note
  opens it in place),
  **Continue reading** (where you stopped is kept on this PC as you read: the paragraph at the top of the page in each
  chat and each conversation read on one page, the newest 50; when PromptBackup opens, **Pick up where you left off**
  over the list names the one read last, the question it was at, its workspace and when, and **Continue reading** goes
  back to that paragraph, in the chat or on one page, its answer unfolded, marked a moment and with the keys there so a
  screen reader reads on from it; a reload or Back goes back to it too; **Dismiss** stops offering it, and a chat read
  to the end or deleted since is not offered),
  **Starred in your own order** (the Starred list keeps the order you give it: a new star goes on top, and each chat's
  Move up and Move down, or Alt+↑ and Alt+↓, move it, with Shift to the top or the bottom, in the Starred list of a
  workspace or of every workspace; a star taken off by mistake and given back returns to its place; the order stays
  through Recently deleted and backups),
  notebooks, save-to-notes,
  **Export** from any prompt/note dialog (an answer's whole conversation, or the answer alone) or **Export selected**
  for several items: a **Markdown file** (.md) for Obsidian, Notion or any editor — YAML properties (title, dates,
  workspace, models, tags), every text word for word, links to stored pictures pointing at the app; a **PDF**
  through the browser's "Save as PDF", so formatting, emoji and any language come out exactly as in the app; or a
  **web page** (.html): one file laid out as the PDF with the stored pictures inside (up to 100 MB of them), so it
  opens in any browser, offline and without PromptBackup; it loads nothing and runs no script, and videos and sound
  link to the app)
- **Connect your AI tool** (at the bottom of the sidebar, on the first screen and in Quick actions): pick your tool —
  Claude Code, Claude Desktop, GitHub Copilot, Visual Studio, Cursor, Windsurf, Codex, Gemini CLI and the rest of
  [the guide](connect-ai-tools.md) — and get its MCP settings with the address the app is open on, where to paste them,
  the standing instruction with the tool's id, how to check, and "Not yet tested" where the connection has not been
  tried; **Copy** copies each block exactly. It works before anything is saved and needs no internet. The cloud edition
  has the same on its [account page](cloud.md), with a new token in the settings.
- **MCP server** `prompt-backup` — streamable HTTP (stateless) at `http://localhost:18080/mcp`, and SSE at
  `http://localhost:18080/sse` (+ `/mcp/message`)
- **REST API** — `http://localhost:18080/api/...`; **Actuator** — `/actuator/health`, `/actuator/info`

## Sync to cloud

Copies your chats and notes to your PromptBackup Cloud account, which is invite-only for now. It is off until you turn
it on, and nothing is sent while it is off.

**Turn it on:** choose **Sign in to sync** at the bottom of the sidebar, or **Sign in** in **Backup & restore**, under
**Sync to cloud**. Your browser opens the cloud, where you approve this computer; back here you see the account and how
many chats and notes would go. Nothing is uploaded until you choose **Upload and turn on sync**.

**What follows:** chats and notes you add, edit or delete, about every five minutes, and at once with **Sync now**. A
chat deleted here goes to the cloud's Recently deleted; a note deleted here is deleted there.

**What is sent:** the text of each chat and note with its workspace, notebook, title or conversation name, tags, model,
AI tool and date. The keys and passwords PromptBackup recognises are blanked in the question, the answer, the titles and
the note's text; the check can miss some. A password that reads like a word (under 16 characters, with no digit and
none of `! @ # $ % ^ & * + = ? ~`) is blanked where it is recognised, not wherever else that word stands. Where
something was blanked, the tags PromptBackup added from the text are left out. After an update that improves the check,
what it now blanks differently is sent again at the next sync, replacing the cloud copy (or bringing it back, if you
deleted it there); nothing else is sent again. Workspace and notebook names, and your
own tags, go as they are, except what you blanked out (below) and a tag that holds any other blanked key or password.

**What you blanked out** under **Keys and passwords** is also masked in everything sync sends: wherever else it stands,
in other chats and in notes, in names, titles and tags. What is on this computer is not changed, and chats and notes
already sent are sent again, masked, at the next sync. Copies already in the cloud's Recently deleted are not masked:
empty it there.

Not every value is masked this way, as masking a word would take it out of every chat that says it. Sync can still send
copies of a value under 8 characters; of one that reads like a word or words joined up (letters only, such as
`postgres`, `GOOGLE_CLIENT_SECRET` or a password of letters alone); and of a name in code or a password that looks like
one, such as `input1.value`, `api_key_v2`, `my_pass_12` or `john.smith2024`. None of these is remembered, and the
question before blanking out says so. Of the others only exact copies are masked: not one inside a longer word, in
other capitals, encoded, or a new part of it. For this PromptBackup keeps of each value it masks its SHA-256 and
length, never the value, and backup files carry them (a short or easily guessed password could be worked out from them,
so change a password that others may have seen). Values blanked out before 1.29.0 are not known.

**What stays on this computer:** pictures, videos and sound (their links are part of the text), stars, highlights, the
Prompt library, saved searches, and everything hidden from AI tools. Hiding a chat after it was sent moves its cloud
copy to the cloud's Recently deleted; hiding a workspace deletes the cloud copies of its notes too.

**One way only:** changes made in the cloud don't come back, and sync never changes or deletes what was saved straight
into the cloud. That goes for a chat sync sent that you then save there yourself, or restore one of yours onto: it is
yours from then on, and a later change here goes up as a copy of its own.

**What does not go:** a chat or note too large to send (about 3 MB); the line names its workspace. When a free cloud
plan is full, new chats wait; edits and deletions still go.

**Stop:**

- **Turn off** pauses sync. An upload that is running stops before its next request.
- **Sign out** also forgets this computer's token and revokes it. If the cloud can't be told, you are asked to revoke
  the computer on your account page.
- **Remove the cloud copy** deletes everything sync put in the cloud, from this computer and from your others, then
  signs out. It asks first. The other computers are signed out of the cloud too, so that nothing goes back up; what is on
  them stays, and each syncs again only after you sign in there and confirm. AI tools keep their tokens. Chats wait 30
  days in the cloud's Recently deleted, and count toward a free plan until you empty it there; notes are deleted at once.
  A chat sync sent is removed even if you changed it in the cloud. If it can't finish (the cloud can't be reached, say), sync is turned off, so nothing is uploaded again, and
  the line says why: choose **Remove the cloud copy** again. Until the removal has finished, the upload is not offered
  again; **Turn sync on again** (**Turn sync on** on a computer that sent nothing to this account) is there if you would
  rather keep syncing, and asks first.
- Revoking the computer on your account page stops sync when it next runs.

Signing in to another account asks before anything is uploaded to it, and the first account keeps its copy.

**After a restore into a new installation** sync does not know what it sent before. Chats already in the cloud are not
added again, but notes are added twice, a chat you edit appears twice, and deleting a chat there leaves its old copy in
the cloud. **Remove the cloud copy** takes those too: sign in and choose it, before or after uploading.

**Other computers:** signing in works where the app is opened as `localhost` or `127.0.0.1`. A PromptBackup that other
computers open over the network (a LAN or Kubernetes install) can't be signed in from them.

## Search

| Mode | What it does |
|------|--------------|
| **Full-text** (default) | English stemming; weights prompt A, tags B, response C, model D. Plain words are prefix terms (`kaf boot` → `kaf:* & boot:*`); `"exact phrase"`, `-exclude` and `OR` switch to web-search syntax; `^literal` must appear verbatim (e.g. `^@Transactional`), `-^literal` must not. Queries with no searchable words (`++`, `the`) fall back to substring matching. Highlighted snippets via `ts_headline`. |
| **Fuzzy** | Substring or `word_similarity ≥ 0.3` (typos: `kafak` finds `kafka`); prompt hits score ×1.2 |
| **Exact** | Case-insensitive substring (`%` and `_` literal); prompt hits score 2, response-only 1 |
| **Regex** | PostgreSQL POSIX regex, case-insensitive, validated first; scored like exact |

Scope (`scope`/`field`): prompt + response / prompt / response. Filters: workspace, model, tags (all must match,
`tags=a,b` or repeated `tag=`), date range (`from`/`to`, whole days inclusive). Sort: auto, relevance, newest, oldest.
Snippets: `promptSnippet` / `responseSnippet` with `[[HL]]…[[/HL]]` markers (windows of 220 / 420 chars outside
full-text); a picture stored here shows in them as its words in brackets (`[Sunset over the sea]`, or `[image]`,
`[video]`, `[audio clip]` without words), not its address. Page size 1–200.

The calendar above the date filter shows, for the search on screen, on which days of a month there are chats (darker =
more). Pick a day to see its chats; hold Shift to pick a range; the arrows jump to the nearest month with chats. Keys:
arrows move by a day or a week, Home/End to the ends of the week, Page Up/Down by a month, Enter picks.

Example: `kafka retry "dead letter" -spring ^@Transactional`
