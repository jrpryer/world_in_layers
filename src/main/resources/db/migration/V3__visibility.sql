-- Version 3: admin control over what the public map shows.
-- Changes are made with the local admin app (profile "admin"); the public app only reads these flags.

-- A hidden story disappears from every count, layer and panel. The row stays as a tombstone, so the
-- ingesters (which skip URLs already stored) never take the story in again.
ALTER TABLE story
    ADD COLUMN hidden      boolean NOT NULL DEFAULT false,
    ADD COLUMN hidden_at   timestamptz,
    ADD COLUMN hidden_note text;

CREATE INDEX story_visible_time ON story (published_at DESC) WHERE NOT hidden;

-- Anything else that can be hidden, by layer:
--   item_id '*'          the whole layer (gone from the layer list; its data and panel sections too)
--   item_id = feature id e.g. a USGS earthquake id, or an ISO country code in a shading layer
--   item_id = row id     e.g. a currency code in "Most valuable currencies"
--   layer_id 'leaders'   item_id = a leader's Wikidata id, hidden from country panels
CREATE TABLE hidden_item (
    layer_id   text        NOT NULL,
    item_id    text        NOT NULL,
    label      text,                       -- what it was, so the admin list is readable
    note       text,                       -- why it was hidden
    hidden_by  text,
    hidden_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (layer_id, item_id)
);

COMMENT ON TABLE hidden_item IS 'Items hidden from the public map by the admin app (layer + item id; item ''*'' = whole layer).';
