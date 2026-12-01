-- World in Layers: build the database anew. DELETES EVERYTHING in it (collected news, hidden stories and
-- items, overrides) and recreates it empty, with PostGIS. The app recreates the tables on its next start.
-- Run as the PostgreSQL superuser, with the app stopped:
--
--   sudo systemctl stop world-in-layers
--   sudo -u postgres psql -v confirm=yes -f deploy/sql/02-reset-database.sql
--   sudo systemctl start world-in-layers
--
-- Take a backup first if anything in it matters (see DEPLOY.md, "Backups").
-- Options: -v db_name=...  -v app_user=...   (defaults: world_in_layers for both)

\set ON_ERROR_STOP on
\if :{?db_name}
\else
  \set db_name world_in_layers
\endif
\if :{?app_user}
\else
  \set app_user world_in_layers
\endif

-- a guard against running it by accident: it needs -v confirm=yes
\if :{?confirm}
\else
  \warn 'This deletes the whole database. To go ahead, run it with:  -v confirm=yes'
  \q
\endif
\if :confirm
\else
  \warn 'This deletes the whole database. To go ahead, run it with:  -v confirm=yes'
  \q
\endif

\echo 'Dropping' :db_name '...'
-- WITH (FORCE) ends any connections still open to it (PostgreSQL 13 and later)
SELECT format('DROP DATABASE IF EXISTS %I WITH (FORCE)', :'db_name') \gexec

SELECT format('CREATE DATABASE %I OWNER %I ENCODING %L TEMPLATE template0', :'db_name', :'app_user', 'UTF8') \gexec
\connect :db_name
CREATE EXTENSION IF NOT EXISTS postgis;

\echo
\echo 'Empty again. Start the app to create the tables.'
