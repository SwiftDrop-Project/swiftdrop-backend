-- Every send of this delivery, over all rounds. attempts counts only the current round (a merchant or admin retry
-- sets it back to 0, so the worker's retry schedule starts again); total_attempts is never reset. Existing rows start
-- at their current attempts (sends before an earlier retry are not known).
ALTER TABLE webhooks.deliveries
    ADD COLUMN total_attempts integer NOT NULL DEFAULT 0
    CONSTRAINT ck_deliveries_total_attempts CHECK (total_attempts >= 0);

UPDATE webhooks.deliveries SET total_attempts = attempts;
