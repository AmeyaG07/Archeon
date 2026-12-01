-- Allow full-length notes and base64/data URLs for cash settlement receipts
ALTER TABLE cash_settlement_requests ALTER COLUMN site_purpose TYPE TEXT;
ALTER TABLE cash_settlement_requests ALTER COLUMN receipt_reference TYPE TEXT;
