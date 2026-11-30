#!/usr/bin/env python3
"""Fails if a tracked file looks like it contains a real secret. Never prints a secret value.

    python3 deployment/tests/check_secrets.py

Checks every file tracked by Git (git ls-files), from the repository root:
  1. no tracked environment, key store or private key file (.env, *.env, *.p12, *.jks, *.key, *.pem),
     except *.example templates;
  2. no PEM private key block;
  3. no literal value of 20+ characters assigned to a secret-like name (TOKEN, PASSWORD, SECRET,
     SIGNING_KEY, API_KEY, ...), unless it is an environment reference (${...}, $VAR) or an obvious
     placeholder (change-me, example, test, <...>, ...).
Reports file:line and the variable name only. Exit status 1 on any finding.
"""
from __future__ import annotations

import re
import subprocess
import sys

SECRET_FILE = re.compile(r"(^|/)\.env$|\.env$|\.p12$|\.pfx$|\.jks$|\.key$|\.pem$")
PRIVATE_KEY = re.compile(r"-----BEGIN (RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----")
ASSIGNMENT = re.compile(
    r"""(?P<name>[A-Za-z_][A-Za-z0-9_]*(TOKEN|PASSWORD|PASSWD|SECRET|SIGNING_KEY|API_KEY|PRIVATE_KEY)[A-Za-z0-9_]*)"""
    r"""["']?\s*(=|:)\s*["']?(?P<value>[^\s"'`,;)}]+)""",
    re.IGNORECASE,
)
# Code rather than data: obj.member.chain, calls/indexing/static members, PowerShell Verb-Noun cmdlets.
CODE = re.compile(r"[A-Za-z_]\w*(\.[A-Za-z_]\w*)+|.*(\(|\[|::).*|[A-Z][A-Za-z]+-[A-Z][A-Za-z]+")
PLACEHOLDER = re.compile(
    r"change|replace|example|placeholder|your|dummy|xxx|sample|fake|test|generate|<|>|local-dev|dev-only|not-a-secret|redacted|\*\*\*",
    re.IGNORECASE,
)


def tracked_files() -> list[str]:
    out = subprocess.run(["git", "ls-files", "-z"], check=True, capture_output=True).stdout
    return [name for name in out.decode("utf-8").split("\0") if name]


def main() -> int:
    findings: list[str] = []
    for name in tracked_files():
        if SECRET_FILE.search(name) and not name.endswith(".example"):
            findings.append(f"{name}: tracked environment, key store or key file")
        if "/node_modules/" in name or name.endswith((".png", ".jpg", ".ico", ".jar", ".war", ".zip", ".woff2")):
            continue
        try:
            with open(name, encoding="utf-8") as stream:
                lines = stream.read().splitlines()
        except (UnicodeDecodeError, OSError):
            continue
        for number, line in enumerate(lines, 1):
            if PRIVATE_KEY.search(line):
                findings.append(f"{name}:{number}: private key block")
            for match in ASSIGNMENT.finditer(line):
                value = match.group("value")
                if len(value) < 20 or value.startswith("$") or PLACEHOLDER.search(value):
                    continue
                if not value.startswith("eyJ") and CODE.fullmatch(value):
                    continue  # an expression (member access, call, cmdlet), not a literal; JWTs still checked
                findings.append(f"{name}:{number}: literal value assigned to {match.group('name')} (value not shown)")
    for finding in findings:
        print(f"check-secrets: {finding}", file=sys.stderr)
    if findings:
        print(f"check-secrets: {len(findings)} finding(s). Move the value to an untracked environment file.", file=sys.stderr)
        return 1
    print("check-secrets: OK, no secret-like value in tracked files")
    return 0


if __name__ == "__main__":
    sys.exit(main())
