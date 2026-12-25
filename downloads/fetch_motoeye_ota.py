#!/usr/bin/env python3
"""Fetch the current MotoEye OTA by emulating the client's request."""

import json
import logging
import pathlib
import urllib.parse
import urllib.request

import ok_logging_setup

ok_logging_setup.install()

LOOKUP_URL = "https://m3.vidoar.com/api/versionFirmware"
LOOKUP_PARAMS = {"device_sn": "1a8b1b8a", "model": "E6+"}
LOOKUP_HEADERS = {"device-type": "1", "client-language": "en"}

top_dir = pathlib.Path(__file__).parent.parent

logging.info("\n🌐 %s", LOOKUP_URL)
lookup_data = urllib.parse.urlencode(LOOKUP_PARAMS).encode()
lookup_req = urllib.request.Request(LOOKUP_URL, lookup_data, LOOKUP_HEADERS)
with urllib.request.urlopen(lookup_req) as reply:
    ota_url = json.loads(reply.read())["data"]["url"]

ota_name = urllib.parse.urlsplit(ota_url).path.split("/")[-1]
ota_path = top_dir / "downloads" / f"motoeye_{urllib.parse.unquote(ota_name)}"
if ota_path.exists():
    logging.warning("exists, skipping: %s", ota_path)
else:
    logging.info("🌐 %s", ota_url)
    urllib.request.urlretrieve(ota_url, ota_path)
    logging.info("✅ %s", ota_path)
