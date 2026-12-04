-- Version 4: stories are kept for a month (news.keep-days, default 31). Older ones are deleted, but counted here
-- first, so the timeline's past months keep their counts on the map (decision D35).

-- How many stories each country had on each day, by effective tier and crisis flag: what the News impact layer
-- counts. Hidden stories aren't counted, as they never were.
CREATE TABLE story_count (
    day          date    NOT NULL,                      -- the UTC day the stories were published
    home_country char(2) NOT NULL,
    tier         text    NOT NULL CHECK (tier IN ('REGIONAL', 'GLOBAL')), -- as it was when they were deleted
    is_crisis    boolean NOT NULL,
    n            integer NOT NULL,
    PRIMARY KEY (day, home_country, tier, is_crisis)
);

COMMENT ON TABLE story_count IS 'Daily story counts per country, kept after the stories themselves are deleted (decision D35).';
