-- World in Layers: the database's role, the database and PostGIS. Run once on a new server, as the
-- PostgreSQL superuser. Safe to run again: whatever already exists is left as it is.
--
--   sudo -u postgres psql -f deploy/sql/01-create-database.sql
--
-- It asks for the app's password (typed twice, not shown). The tables themselves are created by the app
-- on its first start (Flyway, src/main/resources/db/migration), so there's no schema to load here.
--
-- Options (psql variables): -v db_name=...  -v app_user=...   (defaults: world_in_layers for both)

\set ON_ERROR_STOP on
\if :{?db_name}
\else
  \set db_name world_in_layers
\endif
\if :{?app_user}
\else
  \set app_user world_in_layers
\endif

-- the app's login role: owns its database, nothing more (not a superuser, can't create roles or databases)
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE', :'app_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app_user') \gexec

-- its password: from -v app_password=... if given (handy for scripts), otherwise asked for here
\if :{?app_password}
  SELECT format('ALTER ROLE %I PASSWORD %L', :'app_user', :'app_password') \gexec
\else
  \echo 'Choose the password the app will log in with (it goes in /etc/world-in-layers/env):'
  \password :app_user
\endif

-- the database, owned by the app's role, in UTF-8 whatever the server's default
SELECT format('CREATE DATABASE %I OWNER %I ENCODING %L TEMPLATE template0', :'db_name', :'app_user', 'UTF8')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db_name') \gexec

-- PostGIS, which needs a superuser to install (the app's first migration only checks it's there)
\connect :db_name
CREATE EXTENSION IF NOT EXISTS postgis;

\echo
\echo 'Ready. The app creates its tables on first start.'
SELECT current_database() AS database, :'app_user' AS app_role, postgis_lib_version() AS postgis;
