-- Retries a merchant asked for on this delivery (at most 3, checked by the application). Automatic retries and
-- admin retries never change it, and it is never reset. Existing rows start at 0.
ALTER TABLE webhooks.deliveries
    ADD COLUMN merchant_retry_count integer NOT NULL DEFAULT 0
    CONSTRAINT ck_deliveries_merchant_retry_count CHECK (merchant_retry_count >= 0);
