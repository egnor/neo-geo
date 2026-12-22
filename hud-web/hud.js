// Test HUD client: state snapshots arrive over WebSocket at a few Hz,
// and this file tweens and draws them at display rate.
// ES2017 only (no ?. or ??, no class fields): the stock MotoEye WebView is Chromium 66.
"use strict";

(function () {
  var GREEN = "#3f3";
  var DIM = "#196619";
  var W = 640, H = 400;            // logical HUD resolution
  var MAP_RANGE_M = 60;            // meters from center to the map ring
  var INTERP_DELAY_MS = 600;       // render this far behind the newest snapshot

  var canvas = document.getElementById("hud");
  var ctx = canvas.getContext("2d");
  var snaps = [];                  // [{recv, data}], oldest first
  var keyLog = [];
  var socket = null;
  var connState = "connecting";
  var frames = 0, fps = 0, fpsStart = performance.now();
  var chromeVer = (navigator.userAgent.match(/Chrome\/([\d.]+)/) || [])[1] || "?";

  function resize() {
    // The viewport is rounded up to whole CSS pixels (427x267 at 1.5x on the
    // HUD), so round down, and size the canvas to match real pixels exactly
    var dpr = window.devicePixelRatio || 1;
    canvas.width = Math.floor(window.innerWidth * dpr);
    canvas.height = Math.floor(window.innerHeight * dpr);
    canvas.style.width = canvas.width / dpr + "px";
    canvas.style.height = canvas.height / dpr + "px";
  }
  window.addEventListener("resize", resize);
  resize();

  function connect() {
    var url = (location.protocol === "https:" ? "wss://" : "ws://") + location.host + "/ws";
    socket = new WebSocket(url);
    connState = "connecting";
    socket.onopen = function () { connState = "live"; };
    socket.onmessage = function (ev) {
      var data = JSON.parse(ev.data);
      if (data.type !== "state") return;
      snaps.push({ recv: performance.now(), data: data });
      if (snaps.length > 8) snaps.shift();
    };
    socket.onclose = function () {
      connState = "lost";
      setTimeout(connect, 1000);
    };
  }
  connect();

  window.addEventListener("keydown", function (ev) {
    keyLog.push(ev.key + "/" + ev.keyCode);
    if (keyLog.length > 3) keyLog.shift();
    if (socket && socket.readyState === WebSocket.OPEN) {
      socket.send(JSON.stringify({ type: "key", key: ev.key, code: ev.keyCode }));
    }
    ev.preventDefault();
  });

  function lerp(a, b, t) { return a + (b - a) * t; }
  function lerpAngle(a, b, t) {
    var d = ((b - a + 540) % 360) - 180;
    return a + d * t;
  }

  // Interpolated world state at render time, or null before two snapshots arrive.
  function sample(now) {
    if (snaps.length === 0) return null;
    var target = now - INTERP_DELAY_MS;
    var i = snaps.length - 1;
    while (i > 0 && snaps[i - 1].recv > target) i--;
    if (i === 0) return snaps[0].data;
    var a = snaps[i - 1], b = snaps[i];
    var t = Math.max(0, Math.min(1.5, (target - a.recv) / Math.max(1, b.recv - a.recv)));
    var byId = {};
    a.data.players.forEach(function (p) { byId[p.id] = p; });
    return {
      self: {
        x: lerp(a.data.self.x, b.data.self.x, t),
        y: lerp(a.data.self.y, b.data.self.y, t),
        heading: lerpAngle(a.data.self.heading, b.data.self.heading, t),
      },
      players: b.data.players.map(function (p) {
        var q = byId[p.id] || p;
        return { id: p.id, x: lerp(q.x, p.x, t), y: lerp(q.y, p.y, t) };
      }),
      score: b.data.score,
      message: b.data.message,
    };
  }

  // Tell the HUD shell we're healthy: called from the draw loop, and only while
  // state is arriving. If this stops, the shell goes back to looking for a pack.
  var lastPet = 0;
  function petWatchdog(now) {
    var fresh = snaps.length > 0 && now - snaps[snaps.length - 1].recv < 3000;
    if (window.HudShell && fresh && now - lastPet > 1000) {
      window.HudShell.pet();
      lastPet = now;
    }
  }

  function draw(now) {
    petWatchdog(now);
    var sx = canvas.width / W, sy = canvas.height / H, s = Math.min(sx, sy);
    ctx.setTransform(s, 0, 0, s, (canvas.width - W * s) / 2, (canvas.height - H * s) / 2);
    ctx.fillStyle = "#000";
    ctx.fillRect(-W, -H, 3 * W, 3 * H);
    ctx.lineWidth = 2;
    ctx.strokeStyle = GREEN;
    ctx.fillStyle = GREEN;
    ctx.font = "16px monospace";
    ctx.textBaseline = "top";

    var cx = 200, cy = 200, r = 170, mPerPx = MAP_RANGE_M / r;
    var st = sample(now);

    // Range rings
    ctx.strokeStyle = DIM;
    [r / 3, 2 * r / 3].forEach(function (rr) {
      ctx.beginPath(); ctx.arc(cx, cy, rr, 0, 2 * Math.PI); ctx.stroke();
    });
    ctx.strokeStyle = GREEN;
    ctx.beginPath(); ctx.arc(cx, cy, r, 0, 2 * Math.PI); ctx.stroke();

    if (st) {
      // Heading-up map: rotate world by -heading around the player
      var rad = -st.self.heading * Math.PI / 180;
      ctx.save();
      ctx.beginPath(); ctx.arc(cx, cy, r - 1, 0, 2 * Math.PI); ctx.clip();
      ctx.translate(cx, cy);
      ctx.rotate(rad);

      // North tick
      ctx.beginPath(); ctx.moveTo(0, -r); ctx.lineTo(0, -r + 18); ctx.stroke();
      ctx.fillText("N", -5, -r + 20);

      // Grid every 20 m
      ctx.strokeStyle = DIM;
      ctx.lineWidth = 1;
      var g = 20;
      var ox = -(st.self.x % g) / mPerPx, oy = (st.self.y % g) / mPerPx;
      for (var k = -4; k <= 4; k++) {
        var d = k * g / mPerPx;
        ctx.beginPath(); ctx.moveTo(ox + d, -r * 1.5); ctx.lineTo(ox + d, r * 1.5); ctx.stroke();
        ctx.beginPath(); ctx.moveTo(-r * 1.5, oy + d); ctx.lineTo(r * 1.5, oy + d); ctx.stroke();
      }
      ctx.strokeStyle = GREEN;
      ctx.lineWidth = 2;

      // Other players: world meters (x east, y north) to map pixels
      st.players.forEach(function (p) {
        var px = (p.x - st.self.x) / mPerPx, py = -(p.y - st.self.y) / mPerPx;
        ctx.beginPath(); ctx.arc(px, py, 7, 0, 2 * Math.PI); ctx.stroke();
        ctx.save(); ctx.translate(px, py); ctx.rotate(-rad);
        ctx.fillText(p.id, 10, -8);
        ctx.restore();
      });
      ctx.restore();
    }

    // Self marker, always pointing up
    ctx.beginPath();
    ctx.moveTo(cx, cy - 14); ctx.lineTo(cx + 9, cy + 10); ctx.lineTo(cx, cy + 4); ctx.lineTo(cx - 9, cy + 10);
    ctx.closePath(); ctx.stroke();

    // Status column
    var x = 400, y = 30;
    function line(txt) { ctx.fillText(txt, x, y); y += 24; }
    ctx.font = "bold 22px monospace";
    line("NEO GEO");
    ctx.font = "16px monospace";
    line("link  " + connState);
    if (st) {
      line("hdg   " + ((Math.round(st.self.heading) % 360 + 360) % 360) + "\u00b0");
      line("score " + st.score);
      line(st.message || "");
    }
    y = H - 100;
    ctx.fillStyle = DIM;
    line("fps " + fps + "  chrome " + chromeVer.split(".")[0]);
    line("keys " + keyLog.join(" "));
    ctx.fillStyle = GREEN;

    frames++;
    if (now - fpsStart >= 1000) { fps = frames; frames = 0; fpsStart = now; }
    requestAnimationFrame(draw);
  }
  requestAnimationFrame(draw);
})();
