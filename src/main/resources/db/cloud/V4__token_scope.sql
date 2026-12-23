-- What a token may reach: 'full' (made on the account page, for AI tools) or 'sync' (a signed-in computer: only sync).
ALTER TABLE api_token ADD COLUMN scope TEXT NOT NULL DEFAULT 'full' CHECK (scope IN ('full', 'sync'));
