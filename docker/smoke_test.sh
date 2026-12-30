#!/bin/bash

# Starts the image with the compose file and checks that the server answers, that Java has its certificates and that
# Chromium renders a page.
# Needs Docker and Node 22 or later. Removes the container and its volume afterwards.

set -euo pipefail

compose=(docker compose -p suwayomi-smoke-test -f "$(dirname "$0")/docker-compose.yml")

cleanup() {
  ecode=$?
  [ "$ecode" -eq 0 ] || "${compose[@]}" logs --tail 200
  "${compose[@]}" down --volumes
  exit "$ecode"
}
trap cleanup EXIT

"${compose[@]}" up --detach --pull never --wait --wait-timeout 180
curl -fsS http://localhost:4567/api/v1/settings/about
echo

certificates="$("${compose[@]}" exec -T suwayomi keytool -list -cacerts -storepass changeit 2>/dev/null | grep -c trustedCertEntry || true)"
echo "Java trusts $certificates certificates"
if [ "$certificates" -lt 50 ]; then
  echo "The certificate store of Java is incomplete, HTTPS requests would fail"
  exit 1
fi

node --input-type=module <<'EOF'
const socket = new WebSocket('ws://localhost:4567/api/v1/webview')
const fail = (reason) => {
  console.error(`WebView: ${reason}`)
  process.exit(1)
}
setTimeout(() => fail('no frame within 60 seconds'), 60_000)
socket.onerror = () => fail('connection failed')
socket.onclose = (event) => fail(`closed, ${event.code} ${event.reason}`)
socket.onopen = () =>
  socket.send(JSON.stringify({ type: 'loadUrl', url: 'http://localhost:4567/api/v1/webview', width: 500, height: 900 }))
socket.onmessage = ({ data }) => {
  // events are text, rendered frames are binary
  if (typeof data === 'string') return
  console.log(`WebView: rendered a frame of ${data.size} bytes`)
  process.exit(0)
}
EOF
