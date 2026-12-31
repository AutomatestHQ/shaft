#!/usr/bin/env python3
"""Smoke the packaged shaft-mcp server over local stdio and Streamable HTTP."""

from __future__ import annotations

import argparse
import json
import os
import queue
import re
import socket
import stat
import subprocess  # nosec B404 - runs the packaged shaft-mcp server over stdio.
import tempfile
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, TextIO

ROOT = Path(__file__).resolve().parents[2]
NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
PROTOCOL_VERSION = "2025-03-26"
MAIN_CLASS = "com.shaft.mcp.ShaftMcpApplication"
GATEWAY_TOOLS = {
    "shaft_list_toolsets",
    "shaft_find_tools",
    "shaft_describe_tool",
    "shaft_call_tool",
}
EXPECTED_TOOLS = {
    "driver_initialize",
    "browser_navigate",
    "browser_get_current_url",
    "browser_get_page_dom",
    "browser_take_screenshot",
    "mobile_get_contexts",
    "mobile_get_accessibility_tree",
    "element_click",
    "capture_checkpoint",
    "capture_generate_replay",
    "doctor_analyze_failed_allure",
    "doctor_suggest_fix",
}
REMOVED_TOOLS = {"element_click_semantic", "element_type_semantic", "element_click_ai", "element_type_ai"}


def reactor_version() -> str:
    root = ET.parse(ROOT / "pom.xml").getroot()  # nosec B314 - trusted repository pom.xml.
    version = root.findtext("m:version", namespaces=NAMESPACE)
    if not version:
        raise RuntimeError("Root Maven version is missing")
    return version.strip()


def initialize_request(request_id: int = 1) -> dict[str, Any]:
    return {
        "jsonrpc": "2.0",
        "id": request_id,
        "method": "initialize",
        "params": {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {},
            "clientInfo": {"name": "shaft-mcp-smoke", "version": "1.0"},
        },
    }


def start_reader(stream: TextIO, target: queue.Queue[str] | list[str]) -> threading.Thread:
    def read() -> None:
        for line in iter(stream.readline, ""):
            value = line.rstrip("\r\n")
            if isinstance(target, queue.Queue):
                target.put(value)
            else:
                target.append(value)

    thread = threading.Thread(target=read, daemon=True)
    thread.start()
    return thread


def stop_process(process: subprocess.Popen[str]) -> None:
    if process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=10)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=10)


def assert_server(response: dict[str, Any], version: str) -> None:
    server_info = response["result"]["serverInfo"]
    if server_info != {"name": "shaft-mcp", "version": version}:
        raise AssertionError(f"Unexpected MCP server identity: {server_info}")
    instructions = response["result"].get("instructions") or ""
    if len(instructions.encode("utf-8")) > 350:
        raise AssertionError(f"MCP initialize instructions exceed 350 B: {len(instructions.encode('utf-8'))}")


def assert_gateway_tools(response: dict[str, Any]) -> None:
    tools = response["result"]["tools"]
    names = {tool["name"] for tool in tools}
    if names != GATEWAY_TOOLS:
        raise AssertionError(f"Default gateway tools mismatch: {sorted(names)}")
    compact_bytes = len(json.dumps(response["result"], separators=(",", ":")).encode("utf-8"))
    if compact_bytes > 2048:
        raise AssertionError(f"Default gateway tools/list exceeds 2048 B: {compact_bytes}")


def assert_tools(response: dict[str, Any]) -> None:
    tools = response["result"]["tools"]
    names = {tool["name"] for tool in tools}
    missing = EXPECTED_TOOLS - names
    if missing:
        raise AssertionError(f"MCP tools are missing: {sorted(missing)}")
    present_removed = REMOVED_TOOLS & names
    if present_removed:
        raise AssertionError(f"MCP tools still expose removed actions: {sorted(present_removed)}")
    generic_schema_tools = [
        tool["name"]
        for tool in tools
        if re.search(r'"arg\d+"', json.dumps(tool.get("inputSchema", {}), separators=(",", ":")))
    ]
    if generic_schema_tools:
        raise AssertionError(f"MCP tool schemas expose generic parameter names: {sorted(generic_schema_tools)}")


def assert_expected_tool_error(response: dict[str, Any]) -> None:
    result = response.get("result", {})
    content = json.dumps(result).lower()
    if not result.get("isError") or "no active browser session" not in content:
        raise AssertionError(f"Tool call did not reach the expected service error: {response}")


def classpath_for(jar: Path) -> str:
    dependency_dir = jar.parent / "dependency"
    dependencies = sorted(dependency_dir.glob("*.jar"))
    if not dependencies:
        raise FileNotFoundError(f"Runtime dependencies are missing: {dependency_dir}")
    return os.pathsep.join(str(path) for path in [jar, *dependencies])


def java_argfile_quote(value: str) -> str:
    escaped = value.replace("\\", "/").replace('"', '\\"')
    return f'"{escaped}"'


def java_command(jar: Path, name: str, *application_args: str) -> list[str]:
    argfile = jar.parent / f"shaft-mcp-{name}.args"
    argfile.write_text(
        "\n".join([
            "-Dlogback.statusListenerClass=ch.qos.logback.core.status.NopStatusListener",
            "-cp",
            java_argfile_quote(classpath_for(jar)),
            MAIN_CLASS,
            *application_args,
        ]) + "\n",
        encoding="utf-8",
    )
    return ["java", f"@{argfile}"]


def _clean_env(extra: dict[str, str] | None = None) -> dict[str, str]:
    env = dict(os.environ)
    env.pop("SHAFT_MCP_TOOLSETS", None)
    if extra:
        env.update(extra)
    return env


def _write_synthetic_xtool_shim(bin_dir: Path, secret_email: str) -> Path:
    if os.name == "nt":
        shim = bin_dir / "xtool.cmd"
        shim.write_text(
            "@echo off\r\n"
            "if \"%1\"==\"--version\" (\r\n"
            "  echo xtool 1.27.0-e2e\r\n"
            "  exit /b 0\r\n"
            ")\r\n"
            "if \"%1\"==\"auth\" (\r\n"
            f"  echo Logged in. Apple ID: {secret_email} Team: TEAMSECRET99\r\n"
            "  exit /b 0\r\n"
            ")\r\n"
            "if \"%1\"==\"devices\" (\r\n"
            "  echo iPhone 16 Pro E2E [USB]: 00008140-E2E112233445566\r\n"
            "  exit /b 0\r\n"
            ")\r\n"
            "echo OK %*\r\n"
            "exit /b 0\r\n",
            encoding="utf-8",
        )
        return shim
    shim = bin_dir / "xtool"
    shim.write_text(
        "#!/bin/sh\n"
        "case \"$1\" in\n"
        "  --version) printf 'xtool 1.27.0-e2e\\n' ;;\n"
        f"  auth) printf 'Logged in. Apple ID: {secret_email} Team: TEAMSECRET99\\n' ;;\n"
        "  devices) printf 'iPhone 16 Pro E2E [USB]: 00008140-E2E112233445566\\n' ;;\n"
        "  *) printf 'OK %s\\n' \"$*\" ;;\n"
        "esac\n",
        encoding="utf-8",
    )
    shim.chmod(shim.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return shim


def _extract_tool_json(response: dict[str, Any]) -> dict[str, Any]:
    result = response.get("result") or {}
    if result.get("isError"):
        raise AssertionError(f"Expected successful tool call, got error: {response}")
    content = result.get("content") or []
    text = "".join(item.get("text", "") for item in content if isinstance(item, dict))
    parsed = json.loads(text)
    if not isinstance(parsed, dict):
        raise AssertionError(f"Expected JSON object from tool response, got: {text!r}")
    return parsed


def _assert_xtool_e2e_responses(
    preflight_resp: dict[str, Any],
    toolchain_resp: dict[str, Any],
    emulator_resp: dict[str, Any],
    secret_email: str,
) -> None:
    preflight = _extract_tool_json(preflight_resp)
    if int(preflight.get("checkCount") or 0) < 1:
        raise AssertionError(f"doctor_env_preflight returned no checks: {preflight}")

    toolchain = _extract_tool_json(toolchain_resp)
    raw_toolchain = json.dumps(toolchain)
    if not toolchain.get("xtoolAvailable") or not toolchain.get("xtoolAuthenticated"):
        raise AssertionError(f"Synthetic xtool shim was not detected/authenticated: {toolchain}")
    if secret_email in raw_toolchain or "TEAMSECRET99" in raw_toolchain:
        raise AssertionError(f"PII leaked in mobile_toolchain_status response: {raw_toolchain}")

    emulators = _extract_tool_json(emulator_resp)
    connected = emulators.get("connectedIosDevices") or []
    if not any(d.get("udid") == "00008140-E2E112233445566" for d in connected if isinstance(d, dict)):
        raise AssertionError(f"Synthetic iOS device missing from mobile_emulator_list: {emulators}")


def _run_stdio_session(
    jar: Path,
    version: str,
    *,
    all_toolsets: bool,
    extra_env: dict[str, str] | None = None,
    xtool_secret_email: str | None = None,
) -> None:
    label = "stdio-all" if all_toolsets else "stdio-gateway"
    app_args = ("--shaft.mcp.toolsets=all",) if all_toolsets else ()
    process = subprocess.Popen(  # nosec B603 - fixed local java invocation.
        java_command(jar, label, *app_args),
        cwd=ROOT / "shaft-mcp",
        env=_clean_env(extra_env),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        bufsize=1,
    )
    assert process.stdin and process.stdout and process.stderr
    stdout: queue.Queue[str] = queue.Queue()
    stderr: list[str] = []
    start_reader(process.stdout, stdout)
    start_reader(process.stderr, stderr)

    def send(message: dict[str, Any]) -> None:
        process.stdin.write(json.dumps(message, separators=(",", ":")) + "\n")
        process.stdin.flush()

    def response(request_id: int, timeout: int = 45) -> dict[str, Any]:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                line = stdout.get(timeout=0.25)
            except queue.Empty:
                if process.poll() is not None:
                    raise RuntimeError(f"stdio server exited early ({process.returncode}): {stderr[-20:]}")
                continue
            if not line:
                raise AssertionError("stdio stdout contained a blank non-protocol line")
            try:
                message = json.loads(line)
            except json.JSONDecodeError as error:
                raise AssertionError(f"stdio stdout contained non-JSON output: {line!r}") from error
            if message.get("id") == request_id:
                return message
        raise TimeoutError(f"Timed out waiting for stdio response {request_id}: {stderr[-20:]}")

    try:
        send(initialize_request())
        assert_server(response(1), version)
        send({"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}})
        send({"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
        if all_toolsets:
            assert_tools(response(2))
            send({
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {"name": "browser_get_current_url", "arguments": {}},
            })
            assert_expected_tool_error(response(3))
            if xtool_secret_email:
                send({
                    "jsonrpc": "2.0",
                    "id": 4,
                    "method": "tools/call",
                    "params": {"name": "doctor_env_preflight", "arguments": {"surface": "all"}},
                })
                preflight_resp = response(4)
                send({
                    "jsonrpc": "2.0",
                    "id": 5,
                    "method": "tools/call",
                    "params": {"name": "mobile_toolchain_status", "arguments": {"platformName": "iOS"}},
                })
                toolchain_resp = response(5)
                send({
                    "jsonrpc": "2.0",
                    "id": 6,
                    "method": "tools/call",
                    "params": {"name": "mobile_emulator_list", "arguments": {}},
                })
                emulator_resp = response(6)
                _assert_xtool_e2e_responses(preflight_resp, toolchain_resp, emulator_resp, xtool_secret_email)
        else:
            assert_gateway_tools(response(2))
        if not stdout.empty():
            raise AssertionError(f"Unexpected extra stdio output: {list(stdout.queue)}")
    finally:
        stop_process(process)
        if process.poll() is None:
            raise AssertionError("shaft-mcp stdio child process remained alive after stop_process")


def validate_stdio(jar: Path, version: str) -> None:
    _run_stdio_session(jar, version, all_toolsets=False)
    secret_email = "e2e-xtool" + "@example.test"
    with tempfile.TemporaryDirectory(prefix="shaft-mcp-xtool-e2e-") as tmp:
        bin_dir = Path(tmp) / "bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        _write_synthetic_xtool_shim(bin_dir, secret_email)
        path_with_shim = f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}"
        _run_stdio_session(
            jar,
            version,
            all_toolsets=True,
            extra_env={"PATH": path_with_shim},
            xtool_secret_email=secret_email,
        )


def validate_cli_jar_e2e(mcp_jar: Path, cli_jar: Path) -> None:
    """Invoke the packaged shaft-cli JAR against the packaged shaft-mcp JAR with synthetic xtool shim (#8829)."""
    secret_email = "cli-xtool" + "@example.test"
    with tempfile.TemporaryDirectory(prefix="shaft-cli-xtool-e2e-") as tmp:
        bin_dir = Path(tmp) / "bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        _write_synthetic_xtool_shim(bin_dir, secret_email)
        java_cmd = java_command(mcp_jar, "cli-e2e")
        args_file = java_cmd[1].removeprefix("@")
        env = _clean_env({
            "PATH": f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}",
            "SHAFT_MCP_JAR": args_file,
        })
        completed = subprocess.run(  # nosec B603 - fixed local java invocation.
            ["java", "-jar", str(cli_jar), "mobile", "toolchain", "--platform", "iOS", "--json"],
            cwd=ROOT,
            env=env,
            capture_output=True,
            text=True,
            timeout=90,
            check=False,
        )
        if completed.returncode != 0:
            raise AssertionError(
                f"shaft-cli mobile toolchain failed ({completed.returncode}): {completed.stderr} {completed.stdout}"
            )
        if secret_email in completed.stdout or "TEAMSECRET99" in completed.stdout:
            raise AssertionError("PII leaked in shaft-cli mobile toolchain output")
        parsed = json.loads(completed.stdout)
        payload = _extract_tool_json({"result": parsed}) if isinstance(parsed, dict) and "content" in parsed else parsed
        if not isinstance(payload, dict) or payload.get("xtoolAvailable") is not True or payload.get("xtoolAuthenticated") is not True:
            raise AssertionError(f"shaft-cli mobile toolchain did not detect/authenticate synthetic xtool: {payload}")


def free_port() -> int:
    with socket.socket() as server:
        server.bind(("127.0.0.1", 0))
        return int(server.getsockname()[1])


def parse_http_response(body: str) -> dict[str, Any] | None:
    if not body:
        return None
    for line in body.splitlines():
        if line.startswith("data:"):
            return json.loads(line.removeprefix("data:").strip())
    return json.loads(body)


def validate_http(jar: Path, version: str) -> None:
    port = free_port()
    process = subprocess.Popen(  # nosec B603 - fixed local java invocation.
        java_command(
            jar,
            "http",
            "--spring.profiles.active=http",
            f"--server.port={port}",
            "--shaft.mcp.toolsets=all",
        ),
        cwd=ROOT / "shaft-mcp",
        env=_clean_env(),
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    assert process.stdout and process.stderr
    stdout: list[str] = []
    stderr: list[str] = []
    start_reader(process.stdout, stdout)
    start_reader(process.stderr, stderr)
    endpoint = f"http://127.0.0.1:{port}/mcp"

    def post(message: dict[str, Any], session_id: str | None = None) -> tuple[int, Any, str]:
        headers = {
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
            "Mcp-Protocol-Version": PROTOCOL_VERSION,
        }
        if session_id:
            headers["Mcp-Session-Id"] = session_id
        request = urllib.request.Request(
            endpoint,
            data=json.dumps(message, separators=(",", ":")).encode(),
            headers=headers,
            method="POST",
        )
        with urllib.request.urlopen(request, timeout=20) as response:  # nosec B310 - fixed 127.0.0.1 loopback URL.
            return response.status, response.headers, response.read().decode()

    try:
        deadline = time.monotonic() + 45
        while True:
            try:
                status, headers, body = post(initialize_request())
                break
            except (urllib.error.URLError, urllib.error.HTTPError):
                if process.poll() is not None:
                    raise RuntimeError(f"HTTP server exited early ({process.returncode}): {stderr[-20:]}")
                if time.monotonic() >= deadline:
                    raise TimeoutError(f"Timed out waiting for {endpoint}: {stderr[-20:]}")
                time.sleep(0.5)
        if status != 200:
            raise AssertionError(f"Initialize returned HTTP {status}")
        initialize = parse_http_response(body)
        assert initialize
        assert_server(initialize, version)
        session_id = headers.get("Mcp-Session-Id")
        if not session_id:
            raise AssertionError("Streamable HTTP initialize did not return Mcp-Session-Id")

        status, _, body = post(
            {"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}},
            session_id,
        )
        if status != 202 or body:
            raise AssertionError(f"Initialized notification returned HTTP {status}: {body!r}")

        status, _, body = post(
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}},
            session_id,
        )
        tools = parse_http_response(body)
        if status != 200 or not tools:
            raise AssertionError(f"tools/list returned HTTP {status}: {body!r}")
        assert_tools(tools)

        status, _, body = post(
            {
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {"name": "browser_get_current_url", "arguments": {}},
            },
            session_id,
        )
        tool_result = parse_http_response(body)
        if status != 200 or not tool_result:
            raise AssertionError(f"tools/call returned HTTP {status}: {body!r}")
        assert_expected_tool_error(tool_result)
    finally:
        stop_process(process)


def main() -> int:
    version = reactor_version()
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--jar",
        type=Path,
        default=ROOT / "shaft-mcp" / "target" / f"shaft-mcp-{version}.jar",
    )
    parser.add_argument(
        "--cli-jar",
        type=Path,
        default=None,
        help="Optional packaged shaft-cli executable JAR for real CLI->MCP->xtool subprocess E2E.",
    )
    args = parser.parse_args()
    jar = args.jar.resolve()
    if not jar.is_file():
        raise FileNotFoundError(f"Packaged MCP server is missing: {jar}")
    validate_stdio(jar, version)
    validate_http(jar, version)
    if args.cli_jar is not None:
        cli_jar = args.cli_jar.resolve()
        if not cli_jar.is_file():
            raise FileNotFoundError(f"Packaged shaft-cli JAR is missing: {cli_jar}")
        validate_cli_jar_e2e(jar, cli_jar)
    print(f"shaft-mcp {version} passed packaged local stdio (gateway + all + xtool E2E) and HTTP smoke tests.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
