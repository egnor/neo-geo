#!/usr/bin/env python3
"""Test server for the HUD shell: serves hud-web/ and streams fake game state.

Stands in for the pack controller. Advertises itself over mDNS as
_neo-geo._tcp, which is how the HUD shell finds it.
"""

import argparse
import asyncio
import json
import logging
import math
import socket
import time
from pathlib import Path

import aiohttp
import ifaddr
import ok_logging_setup
from aiohttp import web
from zeroconf import ServiceInfo
from zeroconf.asyncio import AsyncZeroconf

WEB_DIR = Path(__file__).resolve().parent
SERVICE_TYPE = "_neo-geo._tcp.local."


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


async def advertise(app: web.Application):
    """Advertises this server over mDNS for as long as the app runs."""
    addresses = [
        ip.ip
        for adapter in ifaddr.get_adapters()
        for ip in adapter.ips
        if isinstance(ip.ip, str) and not ip.ip.startswith("127.")
    ]
    info = ServiceInfo(
        SERVICE_TYPE,
        f"{app['name']}.{SERVICE_TYPE}",
        parsed_addresses=addresses,
        port=app["port"],
        server=f"{socket.gethostname().split('.')[0]}.local.",
    )
    zc = AsyncZeroconf()
    await zc.async_register_service(info, allow_name_change=True)
    logging.info("📣 %s port %d at %s", info.name, info.port, addresses)
    yield
    await zc.async_unregister_all_services()
    await zc.async_close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--rate", type=float, default=2.0, help="state snapshots per second")
    parser.add_argument(
        "--name",
        default=socket.gethostname().split(".")[0],
        help="mDNS instance name, shown on the HUD (default: hostname)",
    )
    args = parser.parse_args()

    app = web.Application()
    app["rate"] = args.rate
    app["t0"] = time.time()
    app["name"] = args.name
    app["port"] = args.port
    app.cleanup_ctx.append(advertise)
    app.router.add_get("/", index)
    app.router.add_get("/ws", ws_handler)
    app.router.add_static("/", WEB_DIR)
    web.run_app(app, host=args.host, port=args.port, print=None)


if __name__ == "__main__":
    ok_logging_setup.install()
    main()
