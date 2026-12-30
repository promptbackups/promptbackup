-- How often a subscription is paid for: everyone's was monthly before there was a choice.
ALTER TABLE subscription ADD COLUMN period TEXT NOT NULL DEFAULT 'monthly' CHECK (period IN ('monthly', 'yearly'));
