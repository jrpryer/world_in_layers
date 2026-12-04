-- Dated flights (survey D37): AeroDataBox's answers, kept so the same flight and day isn't paid for twice.
-- The free plan allows keeping them 7 days, so older rows are deleted.
CREATE TABLE flight_schedule (
    number     text        NOT NULL,          -- "BA286", as the visitor's link has it
    date_local date        NOT NULL,          -- the local date it departs
    fetched_at timestamptz NOT NULL,
    body       text,                          -- the answer (a JSON list of flights); null: none that day
    PRIMARY KEY (number, date_local)
);

-- Units spent on paid-per-call services this month, so a public site can't use up a free plan's allowance.
CREATE TABLE api_usage (
    service text    NOT NULL,                 -- "aerodatabox"
    month   date    NOT NULL,                 -- the month's first day (UTC)
    units   integer NOT NULL,
    PRIMARY KEY (service, month)
);
