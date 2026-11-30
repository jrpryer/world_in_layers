-- Version 2: where each story came from, and every country it involves.

ALTER TABLE story
    -- 'rss' (a curated outlet feed, real headline) or 'gdelt' (GDELT event files, wider coverage)
    ADD COLUMN origin         text    NOT NULL DEFAULT 'rss' CHECK (origin IN ('rss', 'gdelt')),
    -- GDELT's files carry no headlines, so its titles are rebuilt from the article's web address
    ADD COLUMN title_from_url boolean NOT NULL DEFAULT false,
    -- ISO codes of every country the story involves (home_country is the main one)
    ADD COLUMN countries      text[]  NOT NULL DEFAULT '{}';

CREATE INDEX story_countries ON story USING gin (countries);
