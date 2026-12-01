#!/usr/bin/env bash
# Build and (re)start World in Layers on the server: pulls the latest code, builds the jar, swaps it in,
# restarts the service and waits until it answers. Run from your checkout, as your normal user (it uses
# sudo for the install and restart):
#
#   cd ~/world_in_layers && ./deploy/deploy.sh
#
# The database schema updates itself on start (Flyway). If the new version doesn't come up, the previous
# jar is put back. The globe's shape tiles aren't part of the build: it only warns when they're missing
# (DEPLOY.md, step 7).
set -euo pipefail

APP_DIR=/opt/world-in-layers
SERVICE=world-in-layers
HEALTH_URL=http://127.0.0.1:${PORT:-8080}/actuator/health
TILES_URL=http://127.0.0.1:${PORT:-8080}/tiles/divisions.json

cd "$(dirname "$0")/.."

echo "==> Updating the code"
git pull --ff-only

echo "==> Building (tests run on your development machine, which has the test database)"
./mvnw -B -ntp -q -DskipTests package
JAR=$(ls target/world-in-layers-*.jar | grep -v '\.original$' | head -n 1)

echo "==> Installing $JAR"
if [[ -f $APP_DIR/app.jar ]]; then
  sudo cp "$APP_DIR/app.jar" "$APP_DIR/app.jar.previous"
fi
sudo install -m 644 -o root -g root "$JAR" "$APP_DIR/app.jar"
sudo install -m 644 -o root -g root DEPLOY.md "$APP_DIR/DEPLOY.md"

echo "==> Restarting"
sudo systemctl restart "$SERVICE"

for _ in $(seq 1 60); do
  if curl -fsS "$HEALTH_URL" 2>/dev/null | grep -q '"UP"'; then
    echo "==> Up: $(git log -1 --format='%h %s')"
    if ! curl -fsS -o /dev/null "$TILES_URL" 2>/dev/null; then
      echo "!! The globe's countries and regions (divisions.pmtiles) aren't there, so it uses simpler shapes."
      echo "   Build and install them as in DEPLOY.md, step 7 (DIVISIONS_TILES in /etc/world-in-layers/env)."
    fi
    exit 0
  fi
  sleep 2
done

echo "!! It didn't come up within two minutes. Last log lines:"
sudo journalctl -u "$SERVICE" -n 40 --no-pager
if [[ -f $APP_DIR/app.jar.previous ]]; then
  echo "!! Putting the previous version back"
  sudo cp "$APP_DIR/app.jar.previous" "$APP_DIR/app.jar"
  sudo systemctl restart "$SERVICE"
fi
exit 1
