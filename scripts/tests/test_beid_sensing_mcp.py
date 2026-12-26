from __future__ import annotations

from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))

import beid_sensing_mcp as mcp  # noqa: E402

CONTROL = ROOT / "ios" / "Beid" / "Sensing" / "SensingDemoControl.swift"


class SensingMCPTests(unittest.TestCase):
    def test_every_command_of_the_app_is_a_tool(self) -> None:
        source = CONTROL.read_text(encoding="utf-8")
        body = source.split("func run(", 1)[1].split("default: throw", 1)[0]
        commands = set(re.findall(r'^    case "([a-z_]+)":', body, re.M))
        self.assertEqual(commands, set(mcp.TOOLS) - {"launch", "screenshot"})

    def test_the_server_speaks_mcp_over_standard_streams(self) -> None:
        messages = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "advance", "arguments": {}}},
            {"jsonrpc": "2.0", "id": 4, "method": "nothing"},
        ]
        result = subprocess.run(
            [sys.executable, str(ROOT / "scripts" / "beid_sensing_mcp.py")],
            input="\n".join(json.dumps(message) for message in messages),
            capture_output=True, text=True, timeout=30, check=True,
        )
        replies = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertEqual([reply["id"] for reply in replies], [1, 2, 3, 4])
        self.assertEqual(replies[0]["result"]["serverInfo"]["name"], "beid-sensing")
        self.assertEqual(len(replies[1]["result"]["tools"]), len(mcp.TOOLS))
        self.assertTrue(replies[2]["result"]["isError"])
        self.assertIn("seconds", replies[2]["result"]["content"][0]["text"])
        self.assertEqual(replies[3]["error"]["code"], -32601)

    def test_a_command_reaches_the_app_and_its_refusal_comes_back(self) -> None:
        received: list[tuple[str, dict]] = []

        class App(BaseHTTPRequestHandler):
            def do_POST(self) -> None:
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                received.append((self.headers["Content-Type"], body))
                refused = body["command"] == "resume"
                payload = json.dumps({"error": "The signal is not lost."} if refused else {"phase": "recording"}).encode()
                self.send_response(409 if refused else 200)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def log_message(self, *_: object) -> None:
                pass

        server = HTTPServer(("127.0.0.1", 0), App)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        with mock.patch.dict(os.environ, {"BEID_SENSING_PORT": str(server.server_port)}):
            content = mcp.call("detect", {"count": 4, "rssi": -70})
            self.assertEqual(json.loads(content[0]["text"]), {"phase": "recording"})
            with self.assertRaisesRegex(mcp.ToolError, "The signal is not lost."):
                mcp.call("resume", {})
        self.assertEqual(received[0], ("application/json", {"command": "detect", "count": 4, "rssi": -70}))


if __name__ == "__main__":
    unittest.main()
