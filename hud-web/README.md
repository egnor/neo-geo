# HUD test page

`mise run serve-hud-test` serves this directory on port 8080 and streams fake
game state over `/ws` at 2 Hz (`-- --rate 5` to change). The page tweens between
snapshots and draws a heading-up minimap on a 640x400 canvas, with fps, Chromium
version and last keys shown in the corner. Key presses are logged by the server.

The server advertises itself as `_neo-geo._tcp` over mDNS so the HUD shell can
find it. The instance name is the hostname unless you pass `-- --name kit-3`.

`hud.js` must stay ES2017 (Chromium 66 WebView). Check with
`npx acorn --ecma2017 --silent hud-web/hud.js`.
