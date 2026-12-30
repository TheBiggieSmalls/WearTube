#!/usr/bin/env python3
"""Refresh the VisionOS values in config/clients.json from NewPipeExtractor.

Usage: update_clients.py <ClientsConstants.java> [config/clients.json]
The Java file is only searched for string constants; nothing is executed.
"""
import json
import re
import sys


def constant(source, name):
    match = re.search(r'\b%s\s*=\s*"([A-Za-z0-9._,]{1,40})"\s*;' % name, source)
    if not match:
        raise SystemExit(f"{name} not found: NewPipe changed its client; config left unchanged")
    return match.group(1)


def main():
    source = open(sys.argv[1], encoding="utf-8").read()
    path = sys.argv[2] if len(sys.argv) > 2 else "config/clients.json"
    version = constant(source, "VISIONOS_CLIENT_VERSION")
    model = constant(source, "VISIONOS_DEVICE_MODEL")
    os_version = constant(source, "VISIONOS_VERSION")
    ua_os = constant(source, "VISIONOS_USER_AGENT_VERSION")
    with open(path, encoding="utf-8") as fh:
        config = json.load(fh)
    client = next((c for c in config["clients"] if c["name"] == "VISIONOS"), None)
    if client is None:
        raise SystemExit("no VISIONOS entry in config")
    before = json.dumps(config)
    client["version"] = version
    client["userAgent"] = (
        f"com.google.visionos.youtube/{version}({model}; U; CPU visionOS {ua_os} like Mac OS X; {{gl}})"
    )
    client["context"].update(deviceModel=model, osVersion=os_version)
    if json.dumps(config) == before:
        print("no change")
        return
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(config, fh, indent=2)
        fh.write("\n")
    print("updated: VISIONOS", version)


if __name__ == "__main__":
    main()
