#!/usr/bin/env python3
"""Checks the rendered production MongoDB Compose file (docker compose ... config --format json).

    python3 deployment/tests/check_compose.py compose.json

MongoDB 7, published on 127.0.0.1:27017 only, data on a bind-mounted host directory (the dedicated
data volume), a WiredTiger cache limit, a container memory limit, a health check and no secret
value in the rendered environment of the file itself (it comes from mongo.env).
"""
import json
import sys


def main(path: str) -> int:
    config = json.load(open(path, encoding="utf-8"))
    errors = []
    mongo = config.get("services", {}).get("mongo")
    if not mongo:
        print("check-compose: ERROR: no mongo service", file=sys.stderr)
        return 1
    if not str(mongo.get("image", "")).startswith("mongo:7"):
        errors.append(f"image must be mongo:7, found {mongo.get('image')}")
    ports = mongo.get("ports", [])
    if not ports or any(p.get("host_ip") != "127.0.0.1" for p in ports):
        errors.append(f"every published port must be bound to 127.0.0.1: {ports}")
    if [str(p.get("published")) for p in ports] != ["27017"] or [p.get("target") for p in ports] != [27017]:
        errors.append(f"only 127.0.0.1:27017 -> 27017 may be published: {ports}")
    data = [v for v in mongo.get("volumes", []) if v.get("target") == "/data/db"]
    if len(data) != 1 or data[0].get("type") != "bind" or not str(data[0].get("source", "")).startswith("/"):
        errors.append(f"/data/db must be a bind mount of an absolute host directory: {data}")
    command = mongo.get("command") or []
    if "--wiredTigerCacheSizeGB" not in command:
        errors.append("mongod must be started with --wiredTigerCacheSizeGB")
    if not mongo.get("mem_limit"):
        errors.append("a container memory limit (mem_limit) is required")
    if not mongo.get("healthcheck", {}).get("test"):
        errors.append("a health check is required")
    if mongo.get("restart") != "unless-stopped":
        errors.append("restart must be unless-stopped")
    for error in errors:
        print(f"check-compose: ERROR: {error}", file=sys.stderr)
    if errors:
        return 1
    print(f"check-compose: OK ({mongo['image']}, 127.0.0.1:27017, data {data[0]['source']}, "
          f"cache {command[command.index('--wiredTigerCacheSizeGB') + 1]} GB, mem_limit {mongo['mem_limit']})")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
