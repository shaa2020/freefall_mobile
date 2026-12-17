"""Run the API: `python -m freefall_mobile_api [--host 127.0.0.1] [--port 8000]`.

It listens on 127.0.0.1 by default. A phone on USB reaches it through
`adb reverse tcp:8000 tcp:8000`, so nothing is exposed on your network.
"""

from __future__ import annotations

import argparse
import sys

import uvicorn

from .app import configure_logging, create_app
from .settings import Settings, SettingsError


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="freefall-mobile-api")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8000)
    args = ap.parse_args(argv)
    try:
        settings = Settings.from_env()
    except SettingsError as exc:
        print(f"freefall-mobile-api: {exc}", file=sys.stderr)
        return 2
    configure_logging(settings.log_level)
    if args.host not in ("127.0.0.1", "localhost", "::1") and settings.dev_auth:
        print("freefall-mobile-api: refusing to serve anonymous development access on a non-loopback "
              "address; set FFM_API_TOKENS (user_id:token) or use 127.0.0.1 with adb reverse",
              file=sys.stderr)
        return 2
    uvicorn.run(create_app(settings), host=args.host, port=args.port, log_level=settings.log_level.lower(),
                access_log=False)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
