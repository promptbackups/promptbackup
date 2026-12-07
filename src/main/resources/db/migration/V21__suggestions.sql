-- Changes an AI tool suggests for its user's chats (the MCP tool suggest_change, or POST /api/suggestions): move
-- chats to a workspace, name a conversation, or delete chats. A suggestion changes nothing: it waits under Suggestions
-- until the person applies it (or dismisses it), and then it is gone. The chats are kept by id without a foreign key:
-- a chat deleted meanwhile is simply left out when the suggestion is listed or applied.
create table suggestion (
    id         bigserial primary key,
    action     text        not null check (action in ('move', 'rename', 'delete')),
    chat_ids   bigint[]    not null,
    workspace  text,                 -- move: the workspace's name (made when the move is applied, if new)
    title      text,                 -- rename: the conversation's new name
    reason     text,                 -- why, in the AI tool's words
    source     text,                 -- the AI tool that suggested it, e.g. claude-code-mcp
    created_at timestamptz not null default now()
);
