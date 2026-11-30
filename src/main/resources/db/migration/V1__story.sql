-- World in Layers schema, version 1: news stories (decision D1).
-- Flyway applies this once per database; later changes go in new V2__..., V3__... files, never edits here.

-- PostGIS is installed by the database admin (CREATE EXTENSION needs superuser rights);
-- this line only confirms it is there.
CREATE EXTENSION IF NOT EXISTS postgis;

-- One row per collected article.
CREATE TABLE story (
    id               bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    url              text        NOT NULL UNIQUE,
    title            text        NOT NULL,
    summary          text,
    source_name      text,                              -- e.g. "BBC News"
    language         text,                              -- ISO 639-1 code of the article's language
    home_country     char(2),                           -- ISO 3166-1 alpha-2: where the story happened
    location         geometry(Point, 4326),             -- a precise place, when one is known
    published_at     timestamptz NOT NULL,
    ingested_at      timestamptz NOT NULL DEFAULT now(),
    is_crisis        boolean     NOT NULL DEFAULT false, -- the disasters & crises track

    -- What the classifier decided, and why (the matched terms), so QA can see its reasoning.
    tier_auto        text        NOT NULL CHECK (tier_auto IN ('REGIONAL', 'GLOBAL')),
    classifier_hits  jsonb       NOT NULL DEFAULT '[]',

    -- Manual QA: Promote to Global / Demote to Regional. Re-running the classifier only rewrites
    -- tier_auto, so an override is never lost.
    tier_override    text        CHECK (tier_override IN ('REGIONAL', 'GLOBAL')),
    override_by      text,
    override_at      timestamptz,
    override_note    text,

    -- The tier the map uses: the override when there is one, otherwise the classifier's answer.
    tier             text        GENERATED ALWAYS AS (COALESCE(tier_override, tier_auto)) STORED
);

COMMENT ON TABLE story IS 'News articles collected by ingestion, with their Regional/Global impact tier (decision D1).';

-- "What happened in this country recently?" (country panel, 72-hour news layer)
CREATE INDEX story_country_time ON story (home_country, published_at DESC);
-- "What happened worldwide recently?" and the timeline
CREATE INDEX story_time ON story (published_at DESC);
-- stories near a place
CREATE INDEX story_location ON story USING gist (location);
