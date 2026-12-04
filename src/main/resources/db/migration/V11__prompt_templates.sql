-- Prompt templates: prompts people reuse, kept under a name, with {{fields}} to fill in each time. Each one is also a
-- slash command in AI tools connected over MCP; its command name comes from the name (lowercase words joined by
-- hyphens), so two templates can't share one. A new table: existing data is untouched.
CREATE TABLE prompt_template (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       VARCHAR(80)  NOT NULL,
    command    VARCHAR(80)  NOT NULL,
    body       TEXT         NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ux_prompt_template_command UNIQUE (command)
);
