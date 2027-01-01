"""Check the laptop flags that decide which features a Switchboard install will show."""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path


# These switches were already off before the decision-card rule. New off switches need a card.
EXISTING_OFF = {
    "today-actions.json": {"sender_rules", "trash_buttons", "second_read"},
    "briefings.json": {"overnight"},
}
PICKED = {"today-actions.json": {"today_page": "Today, Later, Handled, CoS and the More menu"}}
CARD = re.compile(r"(?:cd-[a-z0-9-]{4,64}|rt-[a-f0-9]{12}:q[1-9][0-9]*)")


def server_checkout() -> Path:
    override = os.environ.get("SWITCHBOARD_SERVER_ROOT")
    if override:
        return Path(override)
    app = Path(__file__).resolve().parents[1]
    try:
        git_dir = subprocess.check_output(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
                                          cwd=app, text=True, stderr=subprocess.DEVNULL).strip()
    except (OSError, subprocess.CalledProcessError):
        return app.parent / "pm-os"
    return Path(git_dir).parent.parent / "pm-os"


def problems(server_root: Path, *, installing: bool = False) -> list[str]:
    issues = []
    for name, existing in EXISTING_OFF.items():
        path = server_root / "system" / "config" / name
        try:
            config = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            config = None
        if not isinstance(config, dict):
            issues.append(f"{name} could not be read. Select the Switchboard laptop checkout.")
            continue

        picked = PICKED.get(name, {})
        decisions = config.get("_release_switches", {})
        if not isinstance(decisions, dict):
            issues.append(f"{name} has an unreadable release switch list.")
            continue
        for key, hidden in picked.items():
            if installing and config.get(key) is not True:
                issues.append(f"{name} hides the selected layout: {hidden}.")
        for key, enabled in config.items():
            if enabled is not False or key.startswith("_") or key in existing or key in picked:
                continue
            decision = decisions.get(key)
            if (not isinstance(decision, dict) or not isinstance(decision.get("hides"), str) or not decision["hides"].strip()
                    or not CARD.fullmatch(str(decision.get("decision_card") or ""))
                    or type(decision.get("owner_picked")) is not bool):
                issues.append(f"{name} has {key} off without what it hides and the answered decision card.")
            elif installing and decision["owner_picked"]:
                issues.append(f"{name} hides a selected feature: {decision['hides']} ({decision['decision_card']}).")
    return issues


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("server_root", type=Path, nargs="?")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--install", action="store_true", help="also refuse if a selected feature is hidden")
    mode.add_argument("--if-present", action="store_true", help="allow app-only build jobs without a laptop checkout")
    args = parser.parse_args(argv)
    root = args.server_root or server_checkout()
    if args.if_present and not args.server_root and not os.environ.get("SWITCHBOARD_SERVER_ROOT") and not root.exists():
        return 0
    issues = problems(root, installing=args.install)
    for issue in issues:
        print(issue, file=sys.stderr)
    return 1 if issues else 0


if __name__ == "__main__":
    sys.exit(main())
