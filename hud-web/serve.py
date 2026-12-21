#!/usr/bin/env python3
"""Test server for the HUD shell: serves hud-web/ and streams fake game state.

Stands in for the pack controller. Point the HUD shell at http://<this host>:<port>/
"""

import argparse
import asyncio
import json
import logging
import math
import time
from pathlib import Path

import aiohttp
import ok_logging_setup
from aiohttp import web

WEB_DIR = Path(__file__).resolve().parent


def fake_state(t: float, score: int) -> dict:
    """Self walks a slow circle; three other players wander around it."""
    self_x, self_y = 30 * math.cos(t / 20), 30 * math.sin(t / 20)
    heading = (90 - math.degrees(t / 20) + 360) % 360  # tangent to the circle, roughly
    players = []
    for i, name in enumerate(["ACE", "BYTE", "CRUX"]):
        a = t / (7 + 3 * i) + i * 2.1
        rr = 25 + 15 * math.sin(t / (11 + i))
        players.append({"id": name, "x": self_x + rr * math.cos(a), "y": self_y + rr * math.sin(a)})
    return {
        "type": "state",
        "t": t,
        "self": {"x": self_x, "y": self_y, "heading": heading},
        "players": players,
        "score": score,
        "message": "SIGNAL ACQUIRED" if int(t) % 10 < 5 else "",
    }


async def ws_handler(request: web.Request) -> web.WebSocketResponse:
    ws = web.WebSocketResponse(heartbeat=5)
    await ws.prepare(request)
    peer = request.remote
    logging.info("🔌 HUD connected from %s (%s)", peer, request.headers.get("User-Agent"))
    rate = request.app["rate"]
    score = 0

    async def sender():
        while not ws.closed:
            await ws.send_str(json.dumps(fake_state(time.time() - request.app["t0"], score)))
            await asyncio.sleep(1 / rate)

    task = asyncio.create_task(sender())
    try:
        async for msg in ws:
            if msg.type == aiohttp.WSMsgType.TEXT:
                data = json.loads(msg.data)
                if data.get("type") == "key":
                    score += 1
                    logging.info("⌨️ %s key %s (%s)", peer, data.get("key"), data.get("code"))
    finally:
        task.cancel()
        logging.info("👋 HUD disconnected from %s", peer)
    return ws


async def index(request: web.Request) -> web.FileResponse:
    return web.FileResponse(WEB_DIR / "index.html")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--rate", type=float, default=2.0, help="state snapshots per second")
    args = parser.parse_args()

    app = web.Application()
    app["rate"] = args.rate
    app["t0"] = time.time()
    app.router.add_get("/", index)
    app.router.add_get("/ws", ws_handler)
    app.router.add_static("/", WEB_DIR)
    web.run_app(app, host=args.host, port=args.port, print=None)


if __name__ == "__main__":
    ok_logging_setup.install()
    main()
