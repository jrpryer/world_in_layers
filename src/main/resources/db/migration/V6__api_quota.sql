-- What a paid API says is left of its plan (decision D37): AeroDataBox's replies through RapidAPI carry the
-- plan's own unit count (X-RateLimit-API-Units-*), which also counts calls made with the same key from
-- elsewhere (a development copy, say). Kept per service, as last seen.
CREATE TABLE api_quota (
    service         text PRIMARY KEY,
    units_limit     integer     NOT NULL,
    units_remaining integer     NOT NULL,
    resets_at       timestamptz NOT NULL,
    seen_at         timestamptz NOT NULL
);
