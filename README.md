# PromptBackup

[![Checks](https://github.com/promptbackups/promptbackup/actions/workflows/checks.yml/badge.svg)](https://github.com/promptbackups/promptbackup/actions/workflows/checks.yml)

Automatic, verbatim backup of AI-chat prompts and responses (GitHub Copilot Chat, Claude Code) per project/workspace,
stored in PostgreSQL with powerful search, curated notes in notebooks, and a web UI. Everything stays on your own
computer. The Windows setup is at https://promptbackups.com.

> [!TIP]
> **Quick start: run it from source in three steps.** Start PostgreSQL in Docker, put its password in `.env`, then run
> `./mvnw spring-boot:run` and open http://localhost:18080. Step by step, with the tests and fixes for common problems:
> **[QUICKSTART.md](QUICKSTART.md)**

PromptBackup is free software under the [GNU General Public License, version 3 or later](LICENSE). Contributions are
welcome ([CONTRIBUTING.md](CONTRIBUTING.md), [code of conduct](CODE_OF_CONDUCT.md)); report security problems
privately ([SECURITY.md](SECURITY.md)).

- **UI** — http://localhost:18080 (search, filters, saved searches, a code library of every code block in the answers,
  the **Prompt library** (the prompts you reuse, with `{{fields}}` to fill in and copy, each also a slash command in
  AI tools: search them, pick by tag or **Starred**, sort by name, most used, recently used or recently added; a copy, a
  **Use** and each run of its slash command count as a use, on this PC only; tags, stars and uses go with backups: a
  restore leaves out a prompt whose slash command is already there, and those beyond the library's 200 prompts, and
  says how many of each),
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
- **MCP server** `prompt-backup` — streamable HTTP (stateless) at `http://localhost:18080/mcp`, and SSE at
  `http://localhost:18080/sse` (+ `/mcp/message`)
- **REST API** — `http://localhost:18080/api/...`; **Actuator** — `/actuator/health`, `/actuator/info`

## Run from source (Spring Boot)

PromptBackup is a Spring Boot app: run it from source with Java 21 on Windows, macOS or Linux. On Windows this also
works where Smart App Control blocks the unsigned setup, because it only needs Java, Git and Docker, which are signed.
The same steps are on the website: https://promptbackups.com/source. The short version, with tests and fixes for
common problems: [QUICKSTART.md](QUICKSTART.md).

Requirements: Java 21 (a JDK), Git, and a PostgreSQL 17 database (Docker starts one in step 1). Maven isn't needed:
the Maven wrapper (`mvnw`, `mvnw.cmd`) fetches it.

1. **Database** (choose your own password). Take the `-alpine` image: the standard `postgres:17` image no longer
   knows older time zone names such as `Asia/Calcutta`, which Java uses on Windows in India, and refuses the
   connection.

   ```bash
   docker run -d --name promptbackup-db --restart unless-stopped -e POSTGRES_DB=promptbackup -e POSTGRES_USER=promptbackup -e POSTGRES_PASSWORD=choose-a-password -p 127.0.0.1:18432:5432 -v promptbackup-db:/var/lib/postgresql/data postgres:17-alpine
   ```

2. **Code and settings.** The database settings go in an untracked `.env` in the directory you start the app from
   (the project root). With the database above, only the password is needed (Windows PowerShell; macOS and Linux in
   the comment):

   ```powershell
   git clone https://github.com/promptbackups/promptbackup
   cd promptbackup
   Set-Content .env 'DB_PASSWORD=choose-a-password'   # echo 'DB_PASSWORD=choose-a-password' > .env
   ```

3. **AI tools, once.** Build the war, then connect Claude Code, GitHub Copilot (VS Code, IntelliJ) and Claude Desktop
   for the current user (`--remove` at the end undoes it); restart them afterwards:

   ```powershell
   .\mvnw.cmd -q clean package -DskipTests                                      # ./mvnw -q clean package -DskipTests
   java -jar (Get-Item target\prompt-store-*.war).FullName setup integrations   # java -jar target/prompt-store-*.war setup integrations
   ```

4. **Start** it and open http://localhost:18080. It runs while the window is open; Ctrl+C stops it.

   ```powershell
   .\mvnw.cmd spring-boot:run   # ./mvnw spring-boot:run   (or: java -jar target/prompt-store-<version>.war)
   ```

5. **Browser extension:** in `chrome://extensions`, turn on Developer mode, click **Load unpacked** and choose the
   `chrome-extension` folder.

Without settings the app uses the database the Windows installer sets up (`127.0.0.1:18432`, database and user
`promptbackup`), which is also where step 1 puts its database. Other settings:

| Variable | Default | Meaning |
|----------|---------|---------|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `jdbc:postgresql://127.0.0.1:18432/promptbackup` / `promptbackup` / – | datasource (`.env` is read from the working directory) |
| `PORT` | `18080` | HTTP port |
| `SERVER_ADDRESS` | `127.0.0.1` | bind address — loopback only, the app has no authentication |
| `PROMPTSTORE_ALLOWED_HOSTS` | `localhost,127.0.0.1,[::1],::1` | browser `Origin` / `Host` values accepted (others get 403) |
| `UI_DIR` | `file:src/main/resources/static/` | UI served from source first, so edits show on refresh |
| `PROMPTSTORE_BACKUP_CRON` | `0 30 2 * * *` | when the nightly backup runs |
| `PROMPTSTORE_ATTACHMENTS_MAX_BYTES` | `104857600` (100 MB) | the largest image, video or audio file kept, uploaded or from an imported ChatGPT download; 1 to 1073741824 (1 GiB) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES` | `17179869184` (16 GiB) | the most bytes of pictures and voice clips one import of a ChatGPT download keeps (it also stops at about twice the download's size) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES` | `50000` | the most picture and voice clip files one import of a ChatGPT download keeps |

Flyway creates/updates the schema on startup. A size setting out of range stops the app at start with a message that
names it. The installed app reads these from `%ProgramData%\PromptBackup\.env` (lines added below the database login
stay through updates; restart the PromptBackup service after a change).

## Install on another PC (no Java, no database needed)

`installer\build.ps1` builds **`PromptBackup-Setup-<version>.exe`**: one wizard that installs the app with its own
Java runtime and its own PostgreSQL 17 as Windows services (http://localhost:18080, starts with Windows), connects
Claude Code and GitHub Copilot (VS Code, IntelliJ) of the installing user, and ships the Chrome extension. Busy ports
can be changed on a Ports page. Updates keep the data and the ports; uninstalling asks before deleting the data. See
[installer](installer/README.md).

## Run as a Windows service / save notes from the browser

- **Windows service** — the Windows setup installs PromptBackup as a service that starts with Windows and restarts
  after a failure; when the app runs out of memory it ends at once (`-XX:+ExitOnOutOfMemoryError`) and Windows starts
  it again, and the page and AI tools are told "PromptBackup ran out of memory", not that the database is down (when
  PostgreSQL runs out, "PromptBackup's database ran out of memory"). After 3 unexpected stops in a row, each less than
  10 minutes after it started, it starts with its background work paused (code library, keys and passwords check,
  checklists, automatic tags) and says so at the top of the page, until it starts again after a normal stop. From a
  build without the setup: `installer\scripts\install.ps1` (see [installer](installer/README.md)).
- **Backups** — every night at 02:30 the app writes a gzip JSON export (all workspaces, notebooks, prompts, notes and
  stored images/videos) to its `backups` folder. Nothing is deleted automatically: backups stay until you delete them
  in **Backup & restore** (sidebar), which also shows **Space used** (what the chats, the notes, the stored images,
  video and audio and Recently deleted take, and the ten largest files with the chats and notes that show each, one
  click away; nothing is deleted from there), backs up now, downloads an export, and restores a backup or an uploaded
  export (a merge: nothing is deleted, duplicates are skipped). Backups and restores of any size and any number of chats
  fit in the installed service's 512 MB heap: a backup is written as it is read, a picture 128 KB at a time, and a
  restore reads the file twice, first everything but the pictures (so a damaged file restores nothing), then the
  pictures one at a time, and holds one lock per workspace, not per chat (while it runs, a chat saved into one of its
  workspaces waits until it ends); an uploaded export must be gzip or JSON and is first saved in the backups folder,
  which needs room for it. Backups and every file a restore writes there (an upload, a copy, each picture) leave 256 MB
  free on its drive: checked when made and every 8 MB, else nothing is written or restored. When a backup fails, the
  page (and **Back up now** at once) says when and why (out of memory, stopped while writing, disk full or almost full,
  database unreachable or out of memory, or what the file system said) until one is written again, also after a restart.
  It imports ChatGPT and Claude history downloads too (a ChatGPT download keeps its pictures and voice clips, shown
  where they were in the chat; importing it again fills them into chats imported before; the ones the download lacks
  stay `[image not imported]`, and **Show the chats with missing pictures** lists those chats), the **Copilot chats VS
  Code keeps** (**Import from VS Code (GitHub Copilot)**: choose
  `%APPDATA%\Code\User` and each request with Copilot's answer becomes a chat with its date and model, in the
  workspace of its project folder, also from folders VS Code no longer lists; what Copilot saved itself through the
  MCP server isn't added twice, and importing again adds only what is new),
  and **Claude Code sessions**: choose the `.claude\projects` folder (Claude Code deletes sessions after 30 days
  unless its `cleanupPeriodDays` setting says otherwise) and
  each message you typed, with Claude's reply, becomes a chat in the workspace of its project; importing again adds
  only what is new, and what Claude Code already saved through the MCP server isn't added twice. Once **PromptBackup -
  Connect AI tools** has connected Claude Code, its own SessionEnd hook keeps every session by itself when it ends,
  before Claude Code can delete it, and keeps the sessions still on the PC the first time: the hook hands each session
  to the app on 127.0.0.1 only and returns at once. Backup & restore says when the last one was kept and what it added,
  with **Turn off** (the hook then takes itself out of Claude Code when the next session ends). An imported chat
  leads back to the original: **Open in ChatGPT** or **Open in Claude** (with **Copy link**) under the open chat and
  while reading it on one page opens that conversation in your browser, and a Claude Code session has **Copy resume
  command** (`cd '<project folder>'; claude --resume <session id>`). They are built only from the id the service
  itself made (a UUID), show nothing for other chats, and open only on your click: the app sends nothing.
- **A second copy of the backups** — so a failed or stolen disk, or a fresh install of Windows, can't take the chats
  and every backup at once: in **Backup & restore**, **Also keep a copy in…** takes a folder on another drive, a USB
  drive, or a folder OneDrive or Google Drive syncs (not a network drive or folder, not Google Drive's own `G:` drive:
  a folder inside My Drive with Google Drive set to Mirror files, and no symbolic link on the way, which could lead to
  another computer). After each backup the app copies it there,
  reads the copy back and checks its size and SHA-256. If the drive isn't plugged in, the copy waits and is made when
  it is back; after 7 days without a copy the page says so. **Back up now** waits at most 20 s for the copy, then says
  it is still being made. Nothing there is deleted unless **Keep only the newest N copies** is ticked, and then only
  older copies this PC made. The same section lists the backups in that folder, **Made by** "This PC" or "Another PC
  or an earlier install", to restore on a new PC or after Windows was reinstalled; one this PC didn't make is restored
  only after you confirm. On Windows the service can't write to your own folders at first: **PromptBackup - Allow
  backup copies** in the Start menu asks Windows for permission and lets the app's service write to that one folder
  only (an empty folder, or one holding only PromptBackup's backups): it adds the service's one entry without Windows
  working out the folder's permissions again, checks that nobody else's access changed, and otherwise puts every
  permission back as it was. A sync app uploads the copies, with every chat and note in them, to its own cloud;
  PromptBackup only writes the file. How it works: [docs/architecture.md](docs/architecture.md).
- **Database outages** — the app starts and keeps serving the UI while PostgreSQL is unreachable; the API and MCP
  answer `503 Database unavailable`, the UI shows a banner, and migrations retry every 15 s until it is back.
- **Chrome extension** — load `chrome-extension` unpacked: a **Save note** button on ChatGPT, Gemini, Claude.ai,
  Copilot and Perplexity answers, plus right-click **Save selection to PromptBackup** on any page. A saved answer keeps
  copies of its images, videos, charts and diagrams (stored in PromptBackup and shown inside the note) and lists its
  sources. See [chrome-extension](chrome-extension/README.md).

## Automatic backup — one-time setup

`node integrations/install-backup-integrations.mjs` (after `mvn package`; it runs the app's
`setup integrations` task) sets up Claude Code for every project (CLI, IntelliJ plugin,
VS Code: user-level MCP server, `~/.claude/CLAUDE.md` instructions, pre-approved tools) and GitHub Copilot in VS Code
and IntelliJ (MCP server + instructions): each answer is backed up with `backup_prompt`, plus "save this as a note"
everywhere. Run from the installed app on Windows, it also adds a Claude Code SessionEnd hook
(`scripts\keep-claude-code-sessions.ps1`, beside the person's own hooks) that hands each session to the app when it
ends; `setup integrations --remove --only CLAUDE_SESSION_HOOK` takes that hook out alone. Details: [integrations/claude-code](integrations/claude-code/README.md).

## Automatic backup (MCP)

| Client | Files | Guide |
|--------|-------|-------|
| Claude Code | `.mcp.json`, `CLAUDE.md`, `settings.json` (tool approvals) | [integrations/claude-code](integrations/claude-code/README.md) |
| Copilot Chat (VS Code) | `.vscode/mcp.json`, `.github/copilot-instructions.md` | [integrations/copilot](integrations/copilot/README.md) |

The instruction files tell the agent to call `backup_prompt` after every answer with the prompt and its full answer
verbatim (identical exchanges are deduplicated per workspace), to save notes only when asked, and to use the search
tools for recall. Eighteen tools: `backup_prompt`, `search_prompts`, `get_prompt`, `list_workspaces`, `list_notebooks`,
`save_note`, `search_notes`, `get_note`, `promote_prompt_to_note`, `star_prompt`, `set_reminder` (the day the user
wants to come back to an answer: `on` yyyy-MM-dd or `days` from today, `remove: true` takes it off), `search_code` (code blocks of earlier
answers, exactly, so an agent can reuse them), `search_highlights` (the passages the user marked, newest first, word
for word with their notes, days and chats: `kind: "decision,question,dead_end"` is a project's record of decisions,
open questions and dead ends, for an agent to read when it starts work there and not to go down a dead end again;
the marks the user said no longer hold come only with `outdated: true`, each with `outdatedAt`), `list_conversations` and `get_conversation` (an earlier conversation
from any AI tool, found by its name or first question, or the largest first with the bytes and files each takes, or for a tidy-up only the short ones nothing was added to for months (`atMostQuestions`, `quietForMonths`), each with its chats for `suggest_change` to offer deleting, and read word for word, oldest question first, in parts of about
30,000 characters, with the chapters its user named; `from: -5` reads its last five questions, so an agent can pick up
where it left off) and `suggest_change` (a change to the user's chats for them to approve: move chats to a
workspace, name a conversation, delete chats, mark a passage of a chat as a decision, an open question or a dead end
(`mark`: its words as `quote`, found in the chat whatever markdown lies between them, with a `note`), or say marks no
longer hold (`outdated`: the `id` each mark carries), with why; it changes nothing until the user applies it under
Suggestions), `list_checklists` and `tick_checklist_item` (what is left on the checklists in the user's answers, each
item with its place and `key`, and ticking one off once it is done: only the tick changes, never the answer, and the
app shows which AI tool ticked it; paged, at most 20 answers and 50 items of each at a time) — no tools that move or
delete chats (that is the user's to do, in the app or its API). A chat that
`search_prompts`, `get_prompt` or `get_conversation` gives carries `marks`: the passages its user marked in it, each
with its `id`, a `decision`, `question`, `dead_end` or `highlight`, word for word (cut to 300 characters) with the user's note, in
the order of its text (a search result carries up to five, its decisions, open questions and dead ends before plain
highlights; a chat read whole up to 50; `marksMore` says how many more), so an agent goes by them over the chat's own words;
a mark that no longer holds (a decision replaced or reversed, a question answered) has `outdatedAt`, so the agent
doesn't build on it. Every
prompt of the prompt library is also an MCP prompt, which AI tools offer as a slash command
(Claude Code: `/mcp__prompt-backup__<name>`, e.g. `/mcp__prompt-backup__security-review src/App.java`); its
`{{fields}}` are the prompt's arguments, and a field left out keeps its placeholder; the first line of its description
(else of its text), cut to 120 characters, describes it, and each `prompts/get` that works counts as a use. `/sse` clients hear when the list
changes; `/mcp` clients see changes when they next connect.
Every client is set up with streamable HTTP (`"type": "http"`, `http://localhost:18080/mcp`; stateless, so connections
survive app restarts); the setup also switches older SSE entries over. SSE (`/sse`) stays available only for clients
without streamable HTTP.

This repository already contains a root `.mcp.json` and `CLAUDE.md`, so Claude Code sessions here back themselves up.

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

## REST API

| Method | Path | Notes |
|--------|------|-------|
| GET | `/api/workspaces`, `/api/workspaces/{id}` | in the user's own order, else by name (numbers in a name in number order); `listRank`: the place in that order, null while they are listed by name; with `promptCount`, `noteCount`, `starredCount`, `path`, `archivedAt` (null while in the sidebar's list; the list also `codeCount` and `highlightCount`), `aiHiddenAt` (null while AI tools may read it) |
| POST / PUT / DELETE | `/api/workspaces[/{id}]` | `{name, description, path}` (name ≤255, unique ignoring case; a new one goes to the end of the user's order, if there is one); delete cascades |
| PUT / DELETE | `/api/workspaces/order` | PUT `{order: [workspace id, …]}` → `{total}`: those named take the first places, the rest (archived ones too) follow as they were; 404 no such workspace, 400 one named twice, none or more than 10,000. DELETE → `{total}`: "Back to A–Z", listed by name again |
| PUT / DELETE | `/api/workspaces/{id}/archive` | archive (out of the sidebar's list, nothing in it changes; again keeps the first time) / restore; a new chat or note saved to an archived workspace restores it |
| PUT / DELETE | `/api/workspaces/{id}/ai-hidden` | hide from AI tools (the MCP tools find and read nothing in it, and a chat or note of it asked for by its id is missing; saving to it still works; again keeps the first time) / let AI tools read it again; backups keep it, and a restore never lets AI tools read a workspace either side hid |
| POST | `/api/prompts` | `{workspace or workspaceId, workspacePath, prompt, response, model, source, tags, conversationId, conversationTitle, capturedAt}` → 201 `Backed up` / 200 `Already backed up` (`conversationTitle`: the conversation's name, ≤200 characters, kept only with a `conversationId`; it also names the conversation's chats that have none, and an exchange sent without one takes the conversation's name) |
| GET | `/api/conversations` | `q` (words or "phrases" that must all be in the name or the first question, ignoring case), `workspaceId`, `sort` (`recent` the last used first, `started` the newest first, `questions` the most first, `name`, `largest` the most space first, then the last used), `page, size` (≤100), `atMost` (1–50), `quietMonths` (1–120) → `{items, total, page, size}`: every conversation once, each `{kind (conversation, session or single), workspaceId, workspace, conversationId, title, question, firstId, lastId, questions, starred, source, startedAt, lastAt, tags, pinnedAt, bytes, files, chatIds}` (`tags`: the tags of its chats, the most used first, at most 5; `pinnedAt`: pinned to the top, null for most; `bytes`, `files`: only with `sort=largest`, else null: the bytes of its questions and answers plus the stored files its chats show, each once, and how many files; `chatIds`: only in a tidy-up, else null), those pinned to the top first, in the order of the Pinned list (not for the MCP tool `list_conversations`: AI tools get the order they ask for); chats without a conversation id go in sessions as the thread bar groups them |
| GET | `/api/conversations?atMost=&quietMonths=` | Tidy up (either one, the other's default 2 questions or 6 months): only the conversations of at most `atMost` questions whose newest question is older than `quietMonths` months, none with a starred answer, pinned to the top or for AI tools, a note kept from it, a highlight, a checklist item left to do or a reminder; each with `chatIds`, its chats; out of range → 400 |
| GET | `/api/conversations/chat-ids` | `atMost`, `quietMonths` (at least one: only for a tidy-up, else 400), `q`, `workspaceId` → `{chatIds, conversations, total}`: Tidy up's **Select all**, every chat of the conversations it finds, the last used first, whole conversations only, at most 10,000 chats (`conversations` of the `total` found); delete them with `/api/prompts/bulk-delete`, move them with `/api/prompts/move` |
| GET | `/api/conversations/pinned` | → `{items, total}`: the conversations pinned to the top (the sidebar's **Pinned**), each once as in `/api/conversations`, in their order (the one set below, a new pin on top; without one, the newest pin first), at most 100 |
| PUT / DELETE | `/api/conversations/pinned/order` | PUT `{order: [chat id, …]}` → `{total}`: puts the pinned conversations in this order, each named by any chat of it (the ones not named follow, as they were); a chat that isn't here → 404, one not in a pinned conversation → 409, a conversation named twice, none or more than 1000 → 400; the order stays when a chat is saved into one, it is renamed or read; unpinned and pinned again, a conversation goes on top; not an edit; backups and Recently deleted keep each one's place (a restore never moves a pin made here) / DELETE → `{total}`: back to the newest pin first |
| PUT / DELETE | `/api/prompts/{id}/pinned` | → `{id, pinnedAt, chats}`: pins that chat's conversation to the top (all its chats; a session as it reads; a chat of neither alone; again keeps the first time) / unpins it (`pinnedAt` null); a chat saved into a pinned conversation later is pinned too; chats carry `pinnedAt`, a conversation's parts `pinned`; not an edit; backups and Recently deleted keep it |
| PUT | `/api/prompts/{id}/conversation-title` | `{title}` → `{title, chats}`: names every chat of that chat's conversation in its workspace (blank: no name; at most 200 characters); 400 for a chat saved without a conversation; not an edit (the chats' times stay) |
| PUT / DELETE | `/api/prompts/{id}/chapter` | `{title}` → `{id, chapter}`: starts a chapter of that name at this question, or renames the one there (at most 200 characters; blank → 400) / removes it → 204; the questions from here to the next chapter are that chapter's (the conversation's parts and outline carry `chapter`); not an edit |
| PUT | `/api/prompts/{id}/question-name` | `{title}` → `{id, questionName}`: gives this question a short name of its own, listed in place of its first words (at most 200 characters; blank takes it away: `questionName` null); the chat, its thread, and the conversation's parts and outline carry `questionName`, and so does `get_conversation` for AI tools; not an edit; backups and Recently deleted keep it |
| PUT / DELETE | `/api/prompts/{id}/ai-pinned` | → `{id, aiPinnedAt, chats}`: pins that chat's conversation for AI tools (all its chats; a session as it reads; a chat of neither alone; again keeps the first time) / unpins it (`aiPinnedAt` null); the MCP server then lists it as a resource `promptbackup://conversations/{first chat id}/{its name}` (at most 100, oldest first; one hidden from AI tools, or in a hidden workspace, is left out), and reading it gives the conversation as get_conversation does; a chat saved into a pinned conversation later is pinned too; chats carry `aiPinnedAt`, a conversation's parts `aiPinned`; not an edit; backups and Recently deleted keep it |
| PUT / DELETE | `/api/prompts/{id}/ai-hidden` | → `{id, aiHiddenAt, chats}`: hides that chat's conversation from AI tools (all its chats; a session as it reads; a chat of neither alone; again keeps the first time) / lets AI tools read it again (`aiHiddenAt` null); the MCP tools then find and read none of its chats, and one asked for by its id is missing; a chat saved into a hidden conversation later is hidden too; chats carry `aiHiddenAt`, a conversation's parts `aiHidden`; not an edit; backups keep it |
| POST | `/api/prompts/bulk` | `{items:[…]}` — all validated first, atomic → `{received, created, duplicates, results}` |
| GET | `/api/prompts` | `workspaceId, page, size` → Spring-Page JSON, newest first |
| GET / PUT / DELETE | `/api/prompts/{id}` | PUT is partial (null = keep); DELETE moves the chat to Recently deleted (`/api/trash`) |
| POST | `/api/prompts/{id}/promote` | `{notebookId or notebook, title, tags, includePrompt}` → 201 note |
| PUT / DELETE | `/api/prompts/{id}/star` | star (starring again keeps the first time) → `{id, starredAt}` / remove the star → 204; not an edit |
| POST | `/api/prompts/{id}/star/move` | `{to, workspaceId}`: `to` is `up`, `down`, `top` or `bottom`, among the starred chats of `workspaceId` (or of every workspace without it) → `{id, position, total}` (1 = the top); a new star goes on top, and `search?starred=true` lists them in this order (`sort=custom` asks for it anywhere: the starred first); not starred → 409; not an edit |
| PUT / DELETE | `/api/prompts/{id}/reminder` | `{on}` (yyyy-MM-dd, at most 10 years ahead; missing or not a day → 400) → `{id, remindOn}`: the day to come back to the chat, from then on due / takes it off → 204 (again is fine); `remindOn` is also on the chat and on search results; not an edit |
| GET | `/api/prompts/reminders` | `q` (words that must all be in the question, the answer or the conversation's name, ignoring case), `today` (the page's day, yyyy-MM-dd; else this PC's) → `{items, total, due, today}`: every chat with a reminder (the first 500), the oldest day first, so the due ones (`remindOn` ≤ `today`) lead; `/api/prompts/reminders/summary?today=` → `{count, due}` for the sidebar |
| GET | `/api/prompts/{id}/checklist` | → `{id, total, open, items: [{position, text, done, key, tickedBy, tickedAt}]}`: the checklist items of the answer (`- [ ] step`, `1. [x] step`, nested or quoted; not in code blocks), in the order the answer view draws their boxes, each done by its tick here, else as the answer wrote it; `key` names the item's words; `tickedAt` when it was ticked, `tickedBy` the AI tool that ticked it (null: you, or nobody); none for an answer without one |
| PUT | `/api/prompts/{id}/checklist/{position}` | `{key, done}` → `{id, position, done, open, total}`: ticks the item off (`done: true`) or unticks it; the answer's text is never changed and it is not an edit; `key` must still name the item at that place (else 409: the answer was edited since); no such item → 404 |
| GET | `/api/checklists` | `q` (words that must all be in the question, the answer or the conversation's name, ignoring case), `workspaceId`, `state` (`open`, the default: only answers with items left; `all`), `page, size` (≤100) → `{items: [{id, workspaceId, workspace, question, questionName, conversationTitle, model, createdAt, total, open, items}], total, page, size, tookMs}`, the newest answer first; `/api/checklists/summary` → `{open, answers, total, pending}` for the sidebar (`pending`: answers saved before 1.16.0 or restored, counted in the background) |
| GET | `/api/prompts/{id}/related` | `limit` (1..20, default 5) → earlier answers to similar questions, most shared distinctive words first; the same conversation is left out |
| GET | `/api/prompts/{id}/answers` | → `{total, answers: [{id, workspaceId, workspace, model, source, createdAt, starredAt}]}`: every answer to the same question (the same characters besides white space, whatever their case), this chat too, oldest first: a retry, the same question in another AI tool, or one asked again later; a question of fewer than 16 such characters (`continue`) lists the chat alone; at most the newest 50, the chat itself always among them |
| GET | `/api/prompts/{id}/thread` | → `{kind, conversationId, position, total, items}`: the exchange's conversation (same `conversationId` in the workspace) or, without one, its session (same `source`, < 1 hour apart), in the order asked; `single` when alone |
| GET | `/api/prompts/{id}/thread/find` | `q` (words or "phrases" that must all be in the question or the answer, ignoring case; nothing else is special) → `{terms, matches, items}`: the exchanges of that conversation (or session), all of it however long, that have them, in the order asked; the first 200 (`matches` counts them all), each `{id, position (in the whole thread, as in the thread bar), createdAt, prompt (a preview), snippet (of the answer, the words between `[[HL]]` and `[[/HL]]`; null when only the question has them), starredAt}` |
| GET | `/api/prompts/{id}/conversation` | `from` (1-based; negative counts from the end) or `before` (the questions just before that one; one past the last: the last ones), `maxChars` (1,000..60,000, default 30,000) → `{kind, conversationId, title, workspace, source, questions, startedAt, lastAt, from, to, next, items}`: that chat's conversation (or session) word for word, in the order asked, as many questions as fit, each `{position, id, createdAt, model, starredAt, prompt, response, promptCut, responseCut, chapter}`; the first (with `before`, the nearest) is always in, cut when it alone is longer (`promptCut` and `responseCut` count the characters left out); `next` is where the following part starts |
| GET | `/api/prompts/{id}/conversation/outline` | → `{total, position, items}`: the questions of that chat's conversation (or session), the first 5,000, each `{position, id, createdAt, prompt (a preview), starredAt, chapter}`; `total` counts them all and `position` is where that chat sits |
| GET | `/api/prompts/{id}/conversation/chapters/suggested` | → `{questions, found, chapters}`: where that chat's conversation (or session) turns to a new topic, from its first 1,000 questions and worked out from their words alone, each `{position, id, name}` (start one with `PUT /api/prompts/{id}/chapter`); none for fewer than six questions or one topic all through, none within two questions of a chapter already there (`found` counts them before those are left out); changes nothing |
| POST | `/api/prompts/bulk-delete` | `{ids:[…]}` → `{deleted}`: the chats move to Recently deleted |
| POST | `/api/prompts/tags` | `{ids:[…] (≤1,000), add:[…], remove:[…], wholeThread}` (`wholeThread: true`: each chat with the rest of its conversation or session, ≤10,000) → `{changed, added: {tag: [ids]}, removed: {tag: [ids]}}`: tags added to the chats that lack them and taken off; a chat whose tags change is tagged by hand from then on (as an edit makes it); the same call the other way round undoes it |
| POST | `/api/prompts/tags/summary` | `{ids:[…] (≤10,000), wholeThread}` → `[{tag, count}]`: the tags of exactly those chats, the most used first |
| GET | `/api/tags` | every tag in use: `[{tag, chats, notes}]`, the most used first, then A to Z |
| POST | `/api/tags/rename` | `{from, to}` → `{chats, notes, merged}`: renamed in every chat and note in its place; onto a tag in use the two become one (`merged`); 404 when nothing has `from` |
| POST | `/api/tags/delete` | `{tag}` → `{chats, notes}`: taken off every chat and note; 404 when nothing has it |
| POST | `/api/prompts/move` | `{ids:[…] (≤1,000), workspaceId or workspace (a name: made on first use), wholeThread}` → `{workspaceId, workspace, moved: [{id, from}], alreadyThere, duplicates, missing}`: the chats change workspace and nothing else (id, times, star, tags, highlights, code and notes stay with them); `wholeThread: true` takes each with the rest of its conversation (or session), however long (≤10,000); a chat whose same question and answer are already in that workspace stays where it is (`duplicates`; of several such twins moved at once, the oldest goes); `from` is where each came from, to move it back |
| GET | `/api/trash` | `q` (words or "phrases" that must all be in the question or the answer, ignoring case; nothing else is special), `page, size` (≤100) → `{items, total, page, size, keepDays}`: Recently deleted, last deleted first, each `{id, workspaceId (null when that workspace was deleted too), workspace, promptPreview, responsePreview, model, source, createdAt, starred, highlightCount, deletedAt, keepUntil}`. A deleted chat is kept 30 days, then deleted for good (checked every hour); it is in no search, count, thread or backup file meanwhile |
| GET | `/api/trash/ids` | `q`, `limit` (default and at most 10,000) → `{total, ids}`: every deleted chat the bin's search finds, last deleted first (Restore all) |
| GET | `/api/trash/summary` | → `{count, keepDays}` |
| POST | `/api/trash/restore` | `{ids:[…]}` → `{restored: [{deletedId, id, workspaceId, workspace, merged}], missing}`: each chat back as it was, under its own id, with its star, tags, times and highlights; notes made from it point at it again; its code blocks and keys are read again (by the background jobs when more than 100 come back at once). A workspace deleted meanwhile is made again by its name. When the same chat was saved again meanwhile, the two become one (`merged`; `id` is that chat's): it gets the star and the highlights. Ids that are no longer there are listed in `missing` |
| DELETE | `/api/trash/{id}` | deletes one for good → 204 (404 when it isn't there) |
| DELETE | `/api/trash` | empties Recently deleted → `{deleted}` |
| GET | `/api/prompts/search` | `q, mode, scope/field, sort, workspaceId, model, tags/tag, from, to, starred, contains, source, page, size` → `{items, total, page, size, tookMs}`; `source` keeps the chats saved by that AI tool (its id exactly, e.g. `copilot-mcp`, as `/facets` lists them); `contains` (repeated or comma-separated: `code`, `image`, `video`, `audio`, `highlight`) keeps the chats holding every kind named; each item says what's inside it: `contents` = `{codeBlocks, languages (≤3, most blocks first), images, videos, audio, highlights}` (media: stored files the chat shows, in its question or answer) |
| GET | `/api/prompts/search/ids` | the search's parameters without `page, size`, plus `limit` (default and at most 10,000) → `{total, items: [{id, workspaceId, starred}]}`: every chat the search finds, not only one page, the first `limit` in the list's order, to act on a whole search at once (Select all) |
| GET | `/api/prompts/calendar` | `month` (`yyyy-MM`, default this month) + the search's `q, mode, scope/field, workspaceId, model, tags/tag, starred, contains, source` (not the dates) → `{month, days: [{date, count}], total, previous, next}`: chats per local day (as the date filter counts them; days without chats left out), and the nearest days with chats before and after the month |
| GET | `/api/recap` | `year` (default this year), `workspaceId` → `{year, total, previousYearTotal, previousYear, nextYear, activeDays, longestStreak: {days, from, to}, busiestDay: {date, count}, months (12), weekdays (7, Monday first), hours (24), days (365 or 366, 1 January first), tools, models, modelCount, workspaces, workspaceCount, topics, code: {blocks, languages, languageCount}, starred, highlights, first, mostAsked: {id, prompt, times}}`: the year's chats, counted on this PC in local time ("Your 2026") |
| GET | `/api/prompts/facets` | `workspaceId` → models + tag counts (≤200) + `contents`: how many chats hold `code`, `image`, `video`, `audio`, `highlight` + `sources`: `[{source, count}]`, the AI tools that saved chats, most first (≤200) |
| GET | `/api/code` | `q` (words or "phrases" that must all appear in the code, ignoring case; nothing else is special), `language` (a name or label: `py` = `python`), `workspaceId, starred, from, to, page, size` (≤100) → `{items, total, page, size, tookMs, languages, pending}`: the fenced code blocks of the answers, newest answer first; `languages` counts blocks per language without the language filter; `pending` = answers not read yet (saved before 1.7.0 or restored; read in the background); code over 20,000 characters is cut at a line end (`truncated`) |
| GET | `/api/code/{id}` | → `{id, promptId, position, language, code, lines}`: the whole block, exactly as in the answer |
| GET / POST | `/api/prompts/{id}/highlights` | the chat's highlights in the order of its text / `{field (prompt or response), quote, prefix, suffix, position, note, kind}` → 201 `{id, promptId, field, quote, prefix, suffix, position, note, kind, outdatedAt, createdAt, updatedAt}`: `kind` is `decision`, `question` (an open one), `dead_end` (tried or ruled out) or null for a plain highlight; `outdatedAt`: when its owner said it no longer holds (null while it holds); a passage word for word as the page shows it (≤20,000 characters), up to 64 characters of the text before and after it (longer is cut) and where it starts (UTF-16), so the page finds it again after an edit moves it; the note is optional (≤10,000 characters); at most 500 per chat. The chat's text never changes; its highlights go away with it, and blanking out a key also blanks it out of them |
| GET | `/api/prompts/{id}/thread/highlights` | `kind` (as the list) → `{items, chats}`: the highlights of that chat's whole conversation (or session), from any of its chats, however long: the chat asked first first and, in a chat, the question's before the answer's; items as in the list; at most 1,000; 404 when the chat doesn't exist. **Continue in new chat** carries its decisions, open questions and dead ends (`kind=decision,question,dead_end`) over |
| GET | `/api/highlights` | `q` (words or "phrases" that must all be in the passage or the note, ignoring case; nothing else is special), `workspaceId`, `kind` (`decision`, `question`, `dead_end`, or several: repeated or `decision,question,dead_end`; none: every highlight; another → 400), `page, size` (≤100), `outdated` (`false`: only what still holds) → `{items, total, page, size}`: every highlight, what still holds first, newest first, with its kind, `outdatedAt` and its chat (`promptId, workspaceId, workspace, promptPreview, promptCreatedAt, model, source, conversationTitle`) |
| GET | `/api/highlights/gather` | `q, workspaceId, kind, outdated` (as the list) → `{items, chats}`: every highlight the list finds, for a note of them (the page's **Save as note**, through `POST /api/notes`): the chat asked first first and, in a chat, the question's before the answer's, each by its place; items as in the list; more than 1,000 → 400 (add words or pick a workspace). In the note, `/?chat=<id>&hl=<highlight id>` opens the app at that chat and passage |
| PUT / DELETE | `/api/highlights/{id}` | `{note}` changes the note (empty takes it away) / remove → 204 |
| PUT | `/api/highlights/{id}/kind` | `{kind}` (`decision`, `question`, `dead_end`, or null or empty for a plain highlight) → the highlight; its note stays; another kind starts it afresh (it holds again). Backups and Recently deleted keep the kind; a version without a kind restores its highlights as plain ones |
| PUT | `/api/highlights/{id}/outdated` | `{outdated}`: `true`, the decision, open question or dead end no longer holds (replaced or reversed, answered, worth trying again; `outdatedAt` keeps when it first stopped holding), `false`, it holds again → the highlight. The mark stays, as history; a plain highlight → 400; missing → 400. Backups and Recently deleted keep it; **Continue in new chat** leaves it out |
| GET / POST | `/api/suggestions` | `q` (words that must all be in the reason, workspace or name, ignoring case) → `{items, total}`: the suggestions waiting, oldest first, each `{id, action, workspace, workspaceId (null: a new one), title, previousTitle, questions, reason, source, createdAt, count, missing, chats, kind, field, quote, note, marks}` (the first 100 chats still there, newest first; a mark: its kind, the field its words were found in, the words and the note; an outdated one: its marks still there, `count` of them still holding) / `{action (move, rename, delete, mark or outdated), ids (≤1,000 chats; rename: one of the conversation; mark: the chat with the words), workspace (move), name (rename, ≤200), kind, quote (≤2,000) and note (≤1,000) (mark: decision, question or dead_end; the quote's words one after another in the chat's answer or question, in any case, whatever markdown lies between them), marks (outdated: ≤100 decisions, open questions or dead ends, one at least still holding), why (≤1,000), source}` → `{id, action, chats, workspace, newWorkspace, title, previousTitle, duplicate, kind, field, quote, marks, kinds}`: kept for the user to decide, nothing else changes (the MCP tool `suggest_change` does the same); unknown chats, a move to where they all are, a chat without a conversation to name, words not in the chat or marked as that kind already, unknown or plain marks, or more than 200 waiting → 400; the same suggestion again → the one waiting |
| GET | `/api/suggestions/summary` | → `{count}`: how many wait (the sidebar's count) |
| POST | `/api/suggestions/{id}/apply` | `{except, anchor}` (the chats or marks left out; a mark: where its words are as the chat shows them, `{quote, prefix, suffix, position}`) → `{id, action, move, deleted, title, previousTitle, chatId, highlightId, added, previousKind, marks}`: does it as the app would (a move's result with where each chat came from, the chats moved to Recently deleted, the conversation's new and previous names, the mark made or the highlight on those words that became the kind, or the marks that no longer hold now), then forgets it; none ticked, or other words than suggested → 400; gone already → 404 |
| DELETE / POST | `/api/suggestions/{id}` / `/api/suggestions/dismiss` | dismiss one → 204 (again is fine) / `{ids}` → `{dismissed}`; the chats stay as they are |
| GET | `/api/ai-reads` | `q` (words that must all be in what the AI tool asked or its name, ignoring case), `page`, `size` (default 20, max 100) → `{items, total, page, size, keepDays}`: what AI tools read over MCP, newest first, each `{id, readAt, tool (the MCP tool), client (the AI tool's name, null when it didn't say), userAgent (how it called itself), asked (the tool's arguments, texts cut at 300 characters), found (matches, the conversation's questions, the workspaces), given (chats and notes it was given), gone (of those, deleted since), chats [{id, workspace, title, question, source}], notes [{id, workspace, notebook, title}]}`; kept 30 days, never in backups |
| GET / DELETE | `/api/ai-reads/summary` / `/api/ai-reads` | → `{count, keepDays}` / clear the list → `{cleared}`; the chats and notes stay as they are |
| GET / POST | `/api/saved-searches` | sorted by name / `{name, view (prompts or notes), workspaceId, notebookId, q, mode, scope, sort, model, tags, from, to, starred, contains, source}` → 201; values as in a search, dates `yyyy-MM-dd`, `source` ≤64; name ≤255, unique ignoring case (`409`); at most 200; a notes search keeps its notebook and drops scope, model, starred, contains and source |
| GET / POST | `/api/templates` | the prompt library, sorted by name / `{name, body, description?, tags?}` → 201 `{id, name, command, body, fields: [{id, label}], createdAt, updatedAt, description, tags, starredAt, useCount, lastUsedAt}`: a prompt to reuse, kept verbatim; description ≤500 characters (an emoji counts as one), at most 10 tags of ≤40 characters (no commas; spaces of any kind trimmed and runs of them made one; one of each whatever its case, as first typed; a list of more than 100 is refused); `{{field}}` = 1-40 letters, digits, spaces, `-` or `_` (spellings like `{{Target language}}` and `{{target-language}}` are one field, id `target_language`; `${{ x }}`, `{{{x}}}` and `{{a.b}}` stay text); `command` = the name in lowercase words joined by `-` (the slash command; unique, `409`); name ≤80, text ≤50,000 characters, ≤20 fields, at most 200 prompts |
| GET / PUT / DELETE | `/api/templates/{id}` | one prompt / `{name, body, description?, tags?}` edits (a description or tags left out stay as they are) / delete → 204 |
| PUT / DELETE | `/api/templates/{id}/star` | star it → the prompt (starring again keeps the first time) / take the star off → 204 |
| POST | `/api/templates/{id}/used` | one more use, counted on this PC (Copy and Use in the page; MCP `prompts/get` counts by itself) → `{useCount, lastUsedAt}`; uses run at once are each counted, and the count stops at 1,000,000,000 |
| GET | `/api/secrets` | `workspaceId` → `{items, total, answers, pending}`: keys, tokens and passwords found in the saved chats, newest chat first (at most 500): `{id, promptId, field (prompt or response), kind, label, replacement, hint, length, before, after, question, workspaceId, workspace, createdAt, model, source}`. Never the value itself: `hint` shows a few of its characters (first 4 and last 4 of a long one), `before`/`after` the text around it on its line and `question` the question's first line, every secret in them masked as `•••`. Found when a chat is saved or edited; `pending` = chats not checked yet (saved before 1.8.0 or restored; checked in the background). Values marked "not a secret" are left out |
| GET | `/api/secrets/summary` | → `{count, answers, pending}` (the sidebar count) |
| POST | `/api/secrets/redact` | `{ids}` (1-500) → `{removed, answers, skipped}`: each value becomes a note like `[OpenAI API key removed]`, the rest of the text stays byte for byte; each chat is changed as an edit. A finding whose text changed since it was checked is skipped and the chat checked again. Backup files made before keep the old text |
| POST / DELETE | `/api/secrets/{id}/ignore` | "Not a secret": the value (by its SHA-256) is no longer listed in any chat → `{removed}` (in how many places it was found) / undo → `{restored}` |
| PUT / DELETE | `/api/saved-searches/{id}` | `{name}` renames (the search stays as saved) / delete → 204. A saved search goes away with its workspace or notebook |
| GET / POST | `/api/notebooks` | `?workspaceId` (with `noteCount`) / `{workspaceId or workspace, name}` |
| GET / PUT / DELETE | `/api/notebooks/{id}` | rename keeps the workspace; delete cascades notes |
| PUT | `/api/notebooks/{id}/note-order` | `{order}`: `edited` (the usual: the last edited first), `newest`, `oldest` or `title`; each notebook has `noteOrder` |
| POST | `/api/notes` | `{notebookId or notebook (+ workspace/workspaceId), title, content, tags, sourcePromptId, sourcePrompt}` — blank title is derived |
| GET / PUT / DELETE | `/api/notes/{id}` | PUT is partial; move with `notebookId` or `notebook` (+ `workspaceId`) |
| POST | `/api/notes/bulk-delete` | `{ids:[…]}` → `{deleted}` |
| PUT / DELETE | `/api/notes/{id}/ai-pinned` | → `{id, aiPinnedAt}`: pins the note for AI tools (again keeps the first time) / unpins it (`aiPinnedAt` null); the MCP server then lists it as a resource `promptbackup://notes/{id}/{its title}` (at most 100, in the order pinned; one in a workspace hidden from AI tools is left out), and reading it gives the note as get_note does; notes carry `aiPinnedAt`; not an edit, and an edit keeps it; backups keep it |
| GET | `/api/notes/search` | prompt-search params + `notebookId`, `notebook`, `order` (`newest`, `oldest` or `title` hold while searching too); full-text OR substring over title/content/tags |
| GET | `/api/notes/facets` | `workspaceId` → tag counts (≤100) |
| POST | `/api/attachments` | raw image/video/audio body, its type as `Content-Type`, `?filename=&sourceUrl=` → 201 (200 if already stored) `{id, url, contentType, filename, size, sourceUrl, createdAt}`; `id` = SHA-256 of the bytes; ≤100 MB (`promptstore.attachments.max-bytes`), other types `415` |
| GET | `/api/attachments/{id}[/{name}]` | the file (range requests for video), served sandboxed (`Content-Security-Policy: sandbox`, `nosniff`), read from the database 128 KB at a time as it is sent (never whole in memory; a range reads only its part). Notes show it with `![alt](/api/attachments/{id}/{name})`; files no note or prompt mentions are deleted nightly at 03:15 once 24 h old |
| GET | `/api/backup/export` | gzip JSON download (`promptbackup-export` v2: everything, attachments base64, saved searches, templates, highlights; v1 files still import), written as it is read from the database; a request the browser marks `Sec-Fetch-Site: cross-site` (a link on another site) → 403; a failure part way breaks the download off, never ending it as a whole-looking file |
| POST | `/api/backup/import` | body = an export (`.json.gz` or `.json`, any size: refused with 400 unless its first bytes are gzip or JSON, written to the backups folder as it arrives (507 `Not enough space` when that would leave less than 256 MB on the drive), restored from there, then deleted) → merge restore `{workspacesCreated, notebooksCreated, promptsImported, promptsSkipped, notesImported, notesSkipped, attachmentsImported, attachmentsSkipped, savedSearchesImported, savedSearchesSkipped, templatesImported, templatesSkipped, templatesLibraryFull, templatesInvalid, highlightsImported, highlightsSkipped}`; a saved search whose name is taken is skipped, and a highlight the chat already has; a prompt of the prompt library whose slash command is taken is skipped (`templatesSkipped`), as are those beyond its 200 prompts (`templatesLibraryFull`) and those with no name or text, over the limits of name and text, or with a NUL character in either, which can't be stored (`templatesInvalid`, even when the library is full). A prompt beyond today's other limits (a file edited by hand, or from another version) never fails the restore: its first 10 tags that can be tags are kept, its description is cut to 500 characters, its uses kept between 0 and 1,000,000,000, and a time in the future becomes the time of the restore. Read twice: everything but the attachments first (valid JSON, a PromptBackup export of a version this server reads, gzip read to its end), then the attachments one at a time; anything wrong → 400 and nothing restored |
| POST | `/api/backup/run` | write a backup file now → 201 `{name, size, createdAt, copies}`; `copies`: how its second copy went, as `GET /api/backup/copies` gives it (waits at most 20 s for it: `copying` while it is still being made), null when no folder was chosen; a failure → "The backup failed. " and what Backup & restore shows, as 507 `Not enough space`, 503 `Out of memory`, `Database unavailable` or `Database out of memory`, else 500 `Backup failed` |
| GET / DELETE | `/api/backup/files`, `/api/backup/files/{name}` | backup folder, schedule, files (newest first) and `failure` / download one (a request the browser marks `Sec-Fetch-Site: cross-site` → 403) / delete one → 204. `failure`: why the last backup failed, `{at, reason, detail}` (`reason`: `memory`, `stopped` (PromptBackup stopped while writing it), `disk_full`, `database`, `database_memory` (PostgreSQL ran out of memory) or `failed`; `detail`: plain words with what to do), until a backup is written again; null when the last one was written. It is kept in `last-backup-failed.txt` in the backups folder, so a restart keeps it |
| GET | `/api/space` | Space used (it only reads) → `{chats, notes, files, recentlyDeleted, largest}`: each part `{count, bytes}` (text in UTF-8 bytes as stored; a note counts its title, text and the question it was kept from); `largest`: the 10 largest stored files, the biggest first, each `{id (SHA-256), filename, contentType, size, createdAt, usedIn, usedMore, inRecentlyDeleted}`, `usedIn` the 3 newest chats and notes that show it (`{kind: chat or note, id, title}`, a chat by its conversation's name else its question, cut to 80 characters), `usedMore` how many more, `inRecentlyDeleted` whether a chat in Recently deleted shows it |
| GET | `/api/background` | → `{paused, message}`: `paused` when PromptBackup stopped unexpectedly 3 times in a row, each less than 10 minutes after it started, and so paused its background work (code library, keys and passwords check, checklists, automatic tags) until a start after a normal stop; `message`: the line the page shows at the top, else null |
| POST | `/api/backup/files/{name}/restore` | merge restore from a backup file (507 `Not enough space` when a picture it unpacks would leave less than 256 MB on the drive) |
| GET / PUT / DELETE | `/api/backup/copies` | Also keep a copy in…: GET → `{folder, chosenAt, keepNewest, lastCopyName, lastCopyAt, waiting, copying, problem, problemDetail, triedAt, nextTryAt, windows}` (`folder` null: none chosen; `problem`: `unplugged`, `missing`, `denied`, `unusable` (it never can be: a network folder, Google Drive's own drive, a symbolic link on the way; why in `problemDetail`), `failed` or null; `nextTryAt`: the next background try); PUT `{folder, keepNewest}` chooses the folder (made when the folder it goes in is there; a test file says whether the app may write there; a network path such as `\\server\share`, Google Drive's own drive (`G:\My Drive\…`, with what to use instead), a folder reached through a symbolic link, the backups folder, a folder in it or one holding it, or a folder in PromptBackup's data folder → 400; a mapped network drive letter isn't there for the service, so it shows as `unplugged`) and copies the newest backup, waiting at most 20 s; `keepNewest` 1-1000, or null to keep every copy; DELETE → 204, no more copies, the ones there stay. The folder belongs to this PC: backups don't carry it |
| POST | `/api/backup/copies/sync` | try again now (**Try again now**, and the Start-menu step **PromptBackup - Allow backup copies** once it allowed the folder) → the same as GET `/api/backup/copies` |
| GET | `/api/backup/copies/files` | the backups in the folder of the copies, newest first → `{folder, problem, problemDetail, files}`, each `{name, size, createdAt, madeHere}` (`madeHere`: this PC made it; shown as **Made by** "This PC" or "Another PC or an earlier install") |
| POST | `/api/backup/copies/files/{name}/restore` | `?fromElsewhere=true` once the person confirmed → merge restore, the same answer as `/api/backup/import`. The copy is first read into the backups folder (and hashed on the way), then restored from there (507 `Not enough space` when the copy or a picture would leave less than 256 MB on the drive). A backup this PC didn't make, or that changed since (not the size and SHA-256 written down when it was made), → 409 without `fromElsewhere`. This PC's copies restore at any size; for one from elsewhere only its chats and notes count towards a limit (a quarter of the app's memory, at least 64 MB, once unpacked; pictures don't count), and past it the 400 points to **Restore from a file**. A copy OneDrive keeps only online → 400 saying to choose **Always keep on this device**; a symbolic link on the way to the folder → 400 |
| POST | `/api/claude-code/sessions` | body = one Claude Code session (a `.jsonl` file), `?round=` the hook's run → the same answer as `/api/import/chats`; only a session is taken (400 otherwise), and 409 while keeping is turned off. What Claude Code's SessionEnd hook calls |
| GET, PUT | `/api/claude-code/keeping` | the line in Backup & restore → `{turnedOff, turnedOffAt, hookAddedAt, hookRemovedAt, lastKeptAt, lastAdded, sessionsKept}` (`lastAdded`: what the hook's last run added); PUT `{turnedOff}` turns keeping off or on again. POST `/keeping/connected` (Connect AI tools put the hook in) and `/keeping/hook-removed` (the hook took itself out) |
| POST | `/api/import/chats` | body = a ChatGPT or Claude history download (the `.zip`, or its conversations JSON) or one Claude Code session (a `.jsonl` file from `.claude/projects`), `?workspace=` optional → `{service, workspace, chats, exchanges, added, alreadyThere, skipped, problems, savedByTool, inProgress, pictures}`. Each exchange is saved like a backed-up prompt (same dedupe, its original date). A ChatGPT `.zip`: the pictures and voice clips its messages point at are stored (`/api/attachments`, each once) and shown in the chat where they were; other files are listed by name (`[file not imported: report.pdf]`), pictures the download lacks stay `[image not imported]`; a chat an earlier import saved with those marker lines gets its pictures in their place (nothing else of it changes). `pictures`: `{kept, keptNew, missing, voiceClips, voiceClipsNew, filledIn, tooLarge, limitBytes, unreadable, tooPacked, overLimit}` (all 0 for other imports). Limits: a file over `promptstore.attachments.max-bytes`, one whose bytes are no image, sound or video, or one that unpacks to more than 20 times its packed size is not kept; one import keeps at most about twice the upload's size, `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES` (16 GiB) and `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES` (50,000) of them, and 2,000 pictures ChatGPT made per chat; a `.zip` of more than 100,000 entries, or whose names come to more than 16 million characters, → 400. A Claude Code session: each typed message with all the text Claude wrote back (no thinking, tool calls or tool output), in the workspace named after the project folder; not added again: what Claude Code saved itself through the MCP server (`savedByTool`) and the same question saved while the exchange ran by Claude Code itself (a source starting with `claude-code-`: its MCP backups, the old Stop hook) or by an earlier import of the session (`alreadyThere`), never another AI tool's chat, one added by hand or another import's (the VS Code import, `POST /api/import/copilot`, counts only Copilot's own the same way: `copilot-…` and backups saved without a source, `mcp`); the last exchange of a session still running waits for the next import (`inProgress`); a question or answer holding a NUL character is skipped with a note, a NUL in the session id, title or model leaves only that detail out, and one in its folder sends the chats to the workspace of a session without a folder |
| POST | `/api/import/copilot/folders` | Import from VS Code (GitHub Copilot), before importing: `{folders: [{key, meta, modified, obsolete}]}` (each VS Code storage folder that holds a chat session: `key` its path in the chosen folder, `meta` its `workspace.json` as read or null, `modified` that file's date in ms, `obsolete` VS Code marked it so; at most 100,000) → `{folders: [{key, workspace, shown}], count, notShown, mostBytes, noFolderWorkspace}`: the workspace each folder's chats go to (null for the Agents window, whose chats name their own; `GitHub Copilot (no folder)` for windows without a folder), whether VS Code still shows the folder, and the largest session file imported (`mostBytes`, 100 MB) |
| POST | `/api/import/copilot` | one part of Import from VS Code, as the page builds it: a first line of JSON `{folders: {key: workspace.json}, files: [{folder, name, size, modified, transferred, skip}]}`, then each file's bytes in that order (at most 2,000 files, a 4 MB first line and 400 MB of files; the page sends at most 20 sessions or about 8 MB, every copy of a session in the same part) → `{sessions, chats, added, alreadyThere, skipped, inProgress, workspaces, unknownFormat, damaged, tooLarge, empty, unreadable, cutShort, truncated, unknownParts, problems}`. Both VS Code formats (`.json`, `.jsonl`) are read as they stream; of several copies of a session the one VS Code shows is used. Each request with Copilot's answer is saved with source `copilot-import`, its date and model, in the workspace of its project folder (requests VS Code or an extension sent get the tag `sent-by-vs-code`); not added again: a chat Copilot saved itself in the request's time (source `copilot-…`, or `mcp`, a backup naming no source) or an earlier import of the session, never another AI tool's chat (`import_match` keeps one such chat for one request across parts and imports); a request still waiting for input, or still being answered in a file written in the last 5 minutes, waits for the next import |

Errors are RFC 9457 problem details (`400` invalid input/regex or text with a NUL character, `403` foreign origin/host,
`404` missing, `409` duplicate or a backup copy this PC didn't make, `413` attachment too large, `415` not an
image/video/audio file, `503` database unavailable, `Database out of memory` when PostgreSQL ran out of memory, or
`Out of memory` when the app ran out of memory (an installed one then restarts by itself), `507` the drive of the
backups folder is full, or almost full (less than 256 MB would be left), `500` database error — details in the server
log).

## More documentation

- [QUICKSTART.md](QUICKSTART.md) — run it from source, step by step
- [docs/architecture.md](docs/architecture.md) — how it is built, in diagrams: context, building blocks, key flows
  (saving a chat, a backup and its second copy, restoring a backup, the allow step, restoring a copy, importing from
  VS Code, importing a ChatGPT download with its pictures) and deployment, with checks after an update
- [docs/adr/](docs/adr/) — decision records
- [docs/release-notes/](docs/release-notes/) — what changed in each release, in plain words
- [installer/README.md](installer/README.md) — the Windows setup; [docker/README.md](docker/README.md) and
  [k8s/kubernetes.yaml](k8s/kubernetes.yaml) — containers
- [mcp/README.md](mcp/README.md), [integrations/claude-code](integrations/claude-code/README.md),
  [integrations/copilot](integrations/copilot/README.md) — connecting AI tools
- [chrome-extension/README.md](chrome-extension/README.md) — the browser extension
- [website/README.md](website/README.md) — the download site promptbackups.com
- [docs/legal/](docs/legal/README.md) — license, privacy policy and the promises they make;
  [docs/store/microsoft-store.md](docs/store/microsoft-store.md) — the Microsoft Store listing

## Develop and verify

```bash
powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1   # everything below in one go, with a summary
mvn test                                   # Testcontainers postgres:17-alpine — Docker must be running
node scripts/test-markdown.js              # UI rendering helpers (snippet markers are HTML-safe)
python scripts/test-roundtrip.py           # against a running instance (default http://localhost:18080)
python scripts/test-workspace-notes.py
python scripts/mcp-smoke-test.py           # /mcp and /sse handshakes, 8 tools, origin guard
```

The scripts create their own workspaces and delete them afterwards. Layout: `workspace`, `prompt`, `notebook`, `note`,
`search` (query parser, SQL builder, snippets), `mcp` (tools + SSE server), `web` (errors, origin guard); schema in
`src/main/resources/db/migration`; UI in `src/main/resources/static`.

## License

Copyright (C) 2026 The PromptBackup authors

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

You should have received a copy of the GNU General Public License along with this program ([LICENSE](LICENSE)). If
not, see <https://www.gnu.org/licenses/>. The parts PromptBackup bundles keep their own licenses:
[installer/THIRD-PARTY-NOTICES.txt](installer/THIRD-PARTY-NOTICES.txt).
