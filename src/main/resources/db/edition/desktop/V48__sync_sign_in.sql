-- Signing in to the cloud from this computer: whose token is stored (null for a pasted one), and which account this
-- computer's chats last went to, so another account is asked about first.
ALTER TABLE sync_setting ADD COLUMN account_email TEXT;
ALTER TABLE sync_setting ADD COLUMN synced_email TEXT;
