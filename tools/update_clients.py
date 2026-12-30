#!/usr/bin/env python3
"""Refresh config/clients.json from yt-dlp's client table.

yt-dlp is patched within days when YouTube changes something. We take only the
clients that need neither a PO token nor a JavaScript player, because WearTube
has neither. The file is read as data (ast); nothing from yt-dlp is executed.

Usage: update_clients.py <_base.py> <_video.py> [config/clients.json]
"""
import ast
import json
import sys

CONTEXT_KEYS = ("deviceMake", "deviceModel", "osName", "osVersion", "androidSdkVersion")


def assigned(tree, name):
    for node in ast.walk(tree):
        if isinstance(node, ast.Assign) and any(getattr(t, "id", None) == name for t in node.targets):
            return node.value
    raise SystemExit(f"{name} not found: yt-dlp changed its layout")


def usable_clients(base_src, video_src):
    """Clients from yt-dlp that work without PO token or JS, preferred first."""
    table = assigned(ast.parse(base_src), "INNERTUBE_CLIENTS")
    entries = {k.value: v for k, v in zip(table.keys, table.values) if isinstance(k, ast.Constant)}
    preferred = list(ast.literal_eval(assigned(ast.parse(video_src), "_DEFAULT_JSLESS_CLIENTS")))
    out = []
    for name in dict.fromkeys(preferred + ["visionos"]):
        node = entries.get(name)
        if node is None:
            continue
        fields = {k.value: v for k, v in zip(node.keys, node.values) if isinstance(k, ast.Constant)}
        js = fields.get("REQUIRE_JS_PLAYER")
        if js is None or ast.literal_eval(js) is not False or "GVS_PO_TOKEN_POLICY" in fields:
            continue
        client = ast.literal_eval(fields["INNERTUBE_CONTEXT"])["client"]
        out.append({
            "name": client["clientName"],
            "version": client["clientVersion"],
            "id": str(ast.literal_eval(fields["INNERTUBE_CONTEXT_CLIENT_NAME"])),
            "userAgent": client["userAgent"],
            "context": {k: client[k] for k in CONTEXT_KEYS if k in client},
            "needsVisitorData": True,
            "budgeted": False,
        })
    return out


def merge(current, fresh):
    """New preferred clients first, then the existing byte-budgeted fallbacks."""
    names = {c["name"] for c in fresh}
    fallbacks = [c for c in current["clients"] if c.get("budgeted", True) and c["name"] not in names]
    return {"schema": 1, "clients": (fresh + fallbacks)[:6]}


def main():
    base, video = (open(p, encoding="utf-8").read() for p in sys.argv[1:3])
    path = sys.argv[3] if len(sys.argv) > 3 else "config/clients.json"
    fresh = usable_clients(base, video)
    if not fresh:
        # Keep the old file and fail loudly: this needs a code change.
        raise SystemExit("yt-dlp no longer has a client without PO token/JS; config left unchanged")
    with open(path, encoding="utf-8") as fh:
        current = json.load(fh)
    updated = merge(current, fresh)
    if updated == current:
        print("no change")
        return
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(updated, fh, indent=2)
        fh.write("\n")
    print("updated:", ", ".join(f"{c['name']} {c['version']}" for c in updated["clients"]))


if __name__ == "__main__":
    main()
