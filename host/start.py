#!/usr/bin/env python3
"""Run a loopback Codex App Server for Codex Pocket."""

import argparse
import os
from pathlib import Path
import secrets
import shutil
import stat
import subprocess
import tempfile


def read_or_create_token(path):
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        if path.is_symlink() or not path.is_file():
            raise ValueError("The token path must be a regular file.")
        if os.name != "nt" and stat.S_IMODE(path.stat().st_mode) & 0o077:
            raise ValueError("The token file must be private. Use chmod 600.")
    else:
        with os.fdopen(fd, "w", encoding="ascii") as file:
            file.write(secrets.token_urlsafe(36))
    token = path.read_text(encoding="ascii").strip()
    if len(token) < 32 or any(char.isspace() for char in token):
        raise ValueError("Use a token file created by this launcher.")
    return token


def serve(args, workspace, codex, token_path):
    token = read_or_create_token(token_path)
    print(f"Workspace: {workspace}\n"
          f"Bridge address: ws://127.0.0.1:{args.port}\n"
          f"Pairing token: {token}\n\n"
          f"USB forwarding: adb reverse tcp:{args.port} tcp:{args.port}\n"
          "Keep this terminal open while using the app.\n", flush=True)
    return subprocess.call(
        [codex, "app-server", "--listen", f"ws://127.0.0.1:{args.port}",
         "--ws-auth", "capability-token", "--ws-token-file", str(token_path)],
        cwd=workspace,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", type=Path, default=Path.cwd())
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--token-file", type=Path, help="Reuse a private pairing token across restarts")
    args = parser.parse_args()
    workspace = args.workspace.expanduser().resolve()
    codex = shutil.which("codex")
    if not workspace.is_dir():
        parser.error(f"Workspace directory does not exist: {workspace}")
    if not codex:
        parser.error("Install the Codex CLI and run codex login first.")
    if not 1024 <= args.port <= 65535:
        parser.error("Choose a port between 1024 and 65535.")
    try:
        if args.token_file:
            return serve(args, workspace, codex, args.token_file.expanduser().absolute())
        with tempfile.TemporaryDirectory(prefix="codex-pocket-") as tmp:
            return serve(args, workspace, codex, Path(tmp) / "token")
    except KeyboardInterrupt:
        return 130
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    raise SystemExit(main())
