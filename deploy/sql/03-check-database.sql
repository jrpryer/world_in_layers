-- World in Layers: a quick health report on the database. Read-only; run as the app's role:
--
--   psql -h localhost -U world_in_layers -d world_in_layers -f deploy/sql/03-check-database.sql
--
-- Shows the PostgreSQL and PostGIS versions, which schema migrations Flyway has applied, and how much news
-- has been collected.

\set ON_ERROR_STOP on
\pset footer off

\echo '== Versions'
SELECT current_setting('server_version') AS postgresql, postgis_lib_version() AS postgis, current_database() AS database;

SELECT to_regclass('flyway_schema_history') IS NOT NULL AS migrated \gset
\if :migrated
  \echo '== Schema migrations (applied by the app at start-up)'
  SELECT version, description, installed_on::timestamp(0) AS installed, success
  FROM flyway_schema_history ORDER BY installed_rank;

  \echo '== News collected'
  SELECT count(*) AS stories,
         count(*) FILTER (WHERE NOT hidden) AS visible,
         count(*) FILTER (WHERE published_at > now() - interval '24 hours') AS last_24_hours,
         count(*) FILTER (WHERE origin = 'rss') AS from_rss,
         count(*) FILTER (WHERE origin = 'gdelt') AS from_gdelt,
         max(ingested_at)::timestamp(0) AS newest
  FROM story;

  \echo '== Hidden by the admin tools'
  SELECT layer_id, count(*) AS items FROM hidden_item GROUP BY layer_id ORDER BY layer_id;
\else
  \echo 'No tables yet: the app creates them on its first start.'
\endif
