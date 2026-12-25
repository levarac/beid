#!/usr/bin/env python3
"""Put beid's Sensing screen into any state, from an agent or a shell.

Without arguments this is an MCP server on stdin and stdout. With arguments it
runs one tool:

    scripts/beid_sensing_mcp.py launch
    scripts/beid_sensing_mcp.py join '{"event_name": "A long event name"}'
    scripts/beid_sensing_mcp.py detect '{"count": 4}'

It talks to `SensingDemoControl` in a Debug build on a simulator. Set
BEID_SIMULATOR to the UDID, and BEID_SENSING_PORT if 8765 is taken.
"""

from __future__ import annotations

import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

BUNDLE_ID = "org.levarac.beid"
PROTOCOL_VERSION = "2025-06-18"

DEVICES = {
    "type": "array",
    "items": {"type": "string"},
    "description": "Ids from the state. Leave it out for every device.",
}
RSSI = {
    "type": "integer",
    "minimum": -100,
    "maximum": -30,
    "description": "Signal strength in dBm: -100 is far, -30 is close.",
}


def _tool(description: str, required: tuple[str, ...] = (), **properties: dict) -> dict:
    return {
        "description": description,
        "inputSchema": {
            "type": "object",
            "properties": properties,
            "required": list(required),
            "additionalProperties": False,
        },
    }


# Every tool but `launch` and `screenshot` is a command of SensingDemoControl.
TOOLS: dict[str, dict] = {
    "launch": _tool(
        "Start the installed Debug build on the simulator, ready for the other tools.",
        text_size={"type": "string", "description": "A simctl content_size, such as large or accessibility-extra-large."},
    ),
    "screenshot": _tool(
        "Take a picture of the simulator screen.",
        path={"type": "string", "description": "Also save the PNG here."},
    ),
    "state": _tool("Read the state of the session, the opening and every device."),
    "join": _tool(
        "Join a made-up event. Nothing is detected until you call detect.",
        event_name={"type": "string"},
    ),
    "detect": _tool(
        "Detect new devices. They stay near and are heard again until they leave. The first one creates the Record.",
        count={"type": "integer", "minimum": 1, "maximum": 100, "default": 1},
        rssi=RSSI,
    ),
    "signal": _tool("Change how strong devices are, to bring them closer or farther.", ("rssi",), rssi=RSSI, devices=DEVICES),
    "leave": _tool("Stop hearing devices. The screen dims them after 30 seconds and drops them later.", devices=DEVICES),
    "return": _tool("Hear devices again that left.", devices=DEVICES),
    "advance": _tool(
        "Move the clock of the screen forward. Devices that are near are heard again at the new time.",
        ("seconds",),
        seconds={"type": "number", "minimum": 0, "maximum": 86400},
    ),
    "closed_rings": _tool(
        "Compare how a ring of the opening moves once the next one is open: 0 stops it (the app's own setting), 0.2 slows it, 1 keeps it turning.",
        ("speed",),
        speed={"type": "number", "minimum": 0, "maximum": 1},
    ),
    "signal_lost": _tool("Lose the signal of a session that has a Record."),
    "resume": _tool("Resume after signal_lost."),
    "bluetooth": _tool("Show the app as if Bluetooth were on or off.", ("on",), on={"type": "boolean"}),
    "saving": _tool(
        "Let saves on the device work or fail. Set it before the first detection to see a Record that is not stored.",
        ("works",),
        works={"type": "boolean"},
    ),
    "done": _tool("Press Done after the opening has finished."),
    "stop": _tool(
        "Press STOP. A session with a Record asks for confirmation first.",
        confirm={"type": "boolean", "description": "Also confirm."},
    ),
    "end_event": _tool("Reach the end of the event's period."),
    "show": _tool(
        "Open another screen while the session goes on.",
        ("screen",),
        screen={"type": "string", "enum": ["now", "sensing", "records"]},
    ),
    "reset": _tool("End the session and remove every Record from this simulator."),
}


class ToolError(Exception):
    pass


def port() -> int:
    return int(os.environ.get("BEID_SENSING_PORT", "8765"))


def simulator() -> str:
    udid = os.environ.get("BEID_SIMULATOR")
    if not udid:
        raise ToolError("Set BEID_SIMULATOR to the UDID of a booted simulator.")
    return udid


def simctl(*arguments: str) -> None:
    result = subprocess.run(["xcrun", "simctl", *arguments], capture_output=True, text=True, timeout=120)
    if result.returncode != 0:
        raise ToolError(f"simctl {arguments[0]} failed: {result.stderr.strip()[-500:]}")


def send(command: str, arguments: dict) -> dict:
    request = urllib.request.Request(
        f"http://127.0.0.1:{port()}/",
        data=json.dumps({**arguments, "command": command}).encode(),
        headers={"Content-Type": "application/json"},
    )
    # The loopback address must not go through a proxy.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(request, timeout=10) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        with error:
            raise ToolError(json.load(error).get("error", str(error))) from error
    except OSError as error:
        raise ToolError("beid does not answer. Call launch first.") from error


def launch(text_size: str | None = None) -> dict:
    udid = simulator()
    if text_size:
        simctl("ui", udid, "content_size", text_size)
    simctl("launch", "--terminate-running-process", udid, BUNDLE_ID, "-beid-sensing-control", str(port()))
    for _ in range(40):
        try:
            return send("state", {})
        except ToolError:
            time.sleep(0.5)
    raise ToolError("beid started but does not answer. Is it a Debug build with SensingDemoControl?")


def screenshot(path: str | None = None) -> bytes:
    with tempfile.TemporaryDirectory() as directory:
        target = Path(path).expanduser().resolve() if path else Path(directory) / "screen.png"
        simctl("io", simulator(), "screenshot", str(target))
        return target.read_bytes()


def call(name: str, arguments: dict) -> list[dict]:
    """Run a tool and return MCP content."""
    if name not in TOOLS:
        raise ToolError(f"Unknown tool: {name}")
    schema = TOOLS[name]["inputSchema"]
    unknown = sorted(set(arguments) - set(schema["properties"]))
    missing = sorted(set(schema["required"]) - set(arguments))
    if unknown or missing:
        raise ToolError(f"{name}: unknown {unknown}, missing {missing}")
    if name == "screenshot":
        picture = base64.b64encode(screenshot(**arguments)).decode()
        return [{"type": "image", "data": picture, "mimeType": "image/png"}]
    state = launch(**arguments) if name == "launch" else send(name, arguments)
    return [{"type": "text", "text": json.dumps(state, indent=2, ensure_ascii=False)}]


def answer(message: dict) -> dict | None:
    """The reply to one JSON-RPC message, or None for a notification."""
    if "id" not in message:
        return None
    reply = {"jsonrpc": "2.0", "id": message["id"]}
    method, params = message.get("method"), message.get("params") or {}
    if method == "initialize":
        return {**reply, "result": {
            "protocolVersion": params.get("protocolVersion", PROTOCOL_VERSION),
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "beid-sensing", "version": "1.0.0"},
            "instructions": "Call launch, join, then detect. Use advance instead of waiting, and screenshot to look.",
        }}
    if method == "ping":
        return {**reply, "result": {}}
    if method == "tools/list":
        return {**reply, "result": {"tools": [{"name": name, **tool} for name, tool in TOOLS.items()]}}
    if method == "tools/call":
        try:
            content = call(params.get("name", ""), params.get("arguments") or {})
            return {**reply, "result": {"content": content}}
        except (ToolError, OSError, subprocess.TimeoutExpired) as error:
            return {**reply, "result": {"content": [{"type": "text", "text": str(error)}], "isError": True}}
    return {**reply, "error": {"code": -32601, "message": f"Unknown method: {method}"}}


def serve() -> None:
    for line in sys.stdin:
        if not line.strip():
            continue
        try:
            message = json.loads(line)
        except ValueError:
            reply = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Not JSON"}}
        else:
            reply = answer(message)
        if reply is not None:
            print(json.dumps(reply), flush=True)


def main(arguments: list[str]) -> int:
    if not arguments:
        serve()
        return 0
    if arguments[0] in ("-h", "--help"):
        print(__doc__)
        for name, tool in TOOLS.items():
            print(f"{name:12} {tool['description']}")
        return 0
    try:
        options = json.loads(arguments[1]) if len(arguments) > 1 else {}
        for item in call(arguments[0], options):
            print(item["text"] if item["type"] == "text" else options.get("path", "Give a path to keep the picture."))
    except (ToolError, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
