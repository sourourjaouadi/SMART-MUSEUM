#!/usr/bin/env python3
"""Release manifest of the Smart Museum five-WAR package: written by build-linux.sh, verified by
verify-release.sh (CI, deploy.yml and the production server).

    release_manifest.py write  <dir> --commit SHA --source-dirty true|false --tests-skipped true|false
                               --public-api-url URL --java V --node V
    release_manifest.py verify <dir> [--expected-commit SHA] [--require-ci] [--ci-run-id ID]
                               [--repository OWNER/NAME] [--ref REF] [--allow-dirty]
                               [--allow-skipped-tests]

Provenance model
  * git_commit is the full commit the sources were checked out from. Missing or malformed -> refused.
  * source_dirty is true when a build input (middleware/, pwa-client/, pwa-admin/, deployment/) had
    uncommitted or untracked, non-ignored changes. Such a package does not correspond to git_commit
    and is refused unless --allow-dirty (local trials only, never for deployment).
  * build_origin is "ci" only when built inside GitHub Actions; the "ci" block then records the
    repository, workflow, run id/attempt, event and ref. The manifest is not signed: on its own a
    "ci" claim is only a label. The trust anchor for CI packages is deploy.yml, which downloads the
    artifact from a GitHub run it has checked through the API (workflow, event, branch, repository,
    commit) and then requires the manifest to agree with that run (--require-ci --ci-run-id
    --repository --ref --expected-commit).
  * The directory must contain exactly the five WARs, SHA256SUMS and release-manifest.json: a
    missing, extra, stale or tampered WAR fails, because the SHA-256 and size of every WAR must match
    both SHA256SUMS and the manifest, written in the same build.

Exit status: 0 when verified, 1 otherwise (every problem is printed). Standard library only.
"""
from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import json
import os
import re
import sys
import zipfile

MANIFEST = "release-manifest.json"
SUMS = "SHA256SUMS"
MANIFEST_VERSION = 2
WARS = (
    "smart-museum-core.war",
    "smart-museum-iam.war",
    "smart-museum.war",
    "smart-museum-client.war",
    "smart-museum-admin.war",
)
PWA_WARS = {"smart-museum-client.war", "smart-museum-admin.war"}
REQUIRED_ENTRIES = {
    "smart-museum-core.war": ("WEB-INF/jboss-web.xml", "WEB-INF/beans.xml"),
    "smart-museum-iam.war": ("WEB-INF/jboss-web.xml", "WEB-INF/beans.xml"),
    "smart-museum.war": ("WEB-INF/jboss-web.xml", "WEB-INF/beans.xml"),
    "smart-museum-client.war": ("index.html", "manifest.webmanifest", "service-worker.js", "WEB-INF/jboss-web.xml"),
    "smart-museum-admin.war": ("index.html", "manifest.webmanifest", "service-worker.js", "WEB-INF/jboss-web.xml"),
}
FORBIDDEN_ENTRY = re.compile(r"(^|/)(\.env|prod\.env|mongo\.env)$|\.p12$|\.key$|\.pem$")
COMMIT = re.compile(r"[0-9a-f]{40}")
API_URL = re.compile(r"https://[A-Za-z0-9.-]+(:[0-9]+)?/api")


def sha256(path: str) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def boolean(value: str) -> bool:
    if value not in ("true", "false"):
        raise argparse.ArgumentTypeError("expected true or false")
    return value == "true"


def ci_block() -> dict | None:
    """GitHub Actions provenance, read from the runner environment; None outside CI."""
    if os.environ.get("GITHUB_ACTIONS") != "true":
        return None
    return {
        "provider": "github-actions",
        "repository": os.environ.get("GITHUB_REPOSITORY", ""),
        "workflow_ref": os.environ.get("GITHUB_WORKFLOW_REF", ""),
        "run_id": os.environ.get("GITHUB_RUN_ID", ""),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT", ""),
        "event": os.environ.get("GITHUB_EVENT_NAME", ""),
        "ref": os.environ.get("GITHUB_REF", ""),
        "sha": os.environ.get("GITHUB_SHA", ""),
    }


def write(args: argparse.Namespace) -> int:
    ci = ci_block()
    artifacts = []
    for war in WARS:
        path = os.path.join(args.dir, war)
        artifacts.append({"file": war, "size_bytes": os.path.getsize(path), "sha256": sha256(path)})
    manifest = {
        "manifest_version": MANIFEST_VERSION,
        "release": "smart-museum",
        "git_commit": args.commit,
        "source_dirty": args.source_dirty,
        "build_origin": "ci" if ci else "local",
        "ci": ci,
        "built_at": _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "java": args.java,
        "node": args.node,
        "public_api_url": args.public_api_url,
        "pwa_data_mode": "api",
        "tests_skipped": args.tests_skipped,
        "artifacts": artifacts,
    }
    with open(os.path.join(args.dir, MANIFEST), "w", encoding="utf-8", newline="\n") as stream:
        json.dump(manifest, stream, indent=2)
        stream.write("\n")
    return 0


def read_sums(path: str, errors: list[str]) -> dict[str, str]:
    sums: dict[str, str] = {}
    with open(path, encoding="utf-8") as stream:
        for number, line in enumerate(stream, 1):
            line = line.rstrip("\r\n")
            if not line:
                continue
            match = re.fullmatch(r"([0-9a-f]{64}) [ *](\S+)", line)
            if not match:
                errors.append(f"{SUMS} line {number} is not '<sha256>  <file>'")
                continue
            digest, name = match.groups()
            if name in sums:
                errors.append(f"{SUMS} lists {name} twice")
            sums[name] = digest
    return sums


def check_war(path: str, war: str, errors: list[str]) -> None:
    try:
        with zipfile.ZipFile(path) as archive:
            bad = archive.testzip()
            names = set(archive.namelist())
    except (zipfile.BadZipFile, OSError) as error:
        errors.append(f"{war} is not a valid WAR (ZIP) file: {error}")
        return
    if bad:
        errors.append(f"{war}: corrupted entry {bad}")
    for entry in REQUIRED_ENTRIES[war]:
        if entry not in names:
            errors.append(f"{war} does not contain {entry}")
    if war not in PWA_WARS and not any(re.fullmatch(r"WEB-INF/lib/smart-museum-contracts-[^/]+\.jar", n) for n in names):
        errors.append(f"{war} does not contain the shared contracts JAR")
    leaked = sorted(n for n in names if FORBIDDEN_ENTRY.search(n))
    if leaked:
        errors.append(f"{war} contains an environment file or key: {', '.join(leaked)}")


def verify(args: argparse.Namespace) -> int:
    errors: list[str] = []
    directory = args.dir
    if not os.path.isdir(directory):
        print(f"verify-release: ERROR: {directory} is not a directory", file=sys.stderr)
        return 1

    expected_files = set(WARS) | {SUMS, MANIFEST}
    present = set(os.listdir(directory))
    for name in sorted(expected_files - present):
        errors.append(f"{name} is missing")
    for name in sorted(present - expected_files):
        errors.append(f"unexpected file in the release: {name}")

    digests: dict[str, str] = {}
    for war in WARS:
        path = os.path.join(directory, war)
        if not os.path.isfile(path):
            continue
        if os.path.getsize(path) == 0:
            errors.append(f"{war} is empty")
            continue
        digests[war] = sha256(path)
        check_war(path, war, errors)

    if SUMS in present:
        sums = read_sums(os.path.join(directory, SUMS), errors)
        if set(sums) != set(WARS):
            errors.append(f"{SUMS} must list exactly the five WARs")
        for war, digest in digests.items():
            if war in sums and sums[war] != digest:
                errors.append(f"{war} does not match {SUMS}")

    manifest: dict = {}
    if MANIFEST in present:
        try:
            with open(os.path.join(directory, MANIFEST), encoding="utf-8") as stream:
                manifest = json.load(stream)
            if not isinstance(manifest, dict):
                raise ValueError("not a JSON object")
        except (ValueError, OSError) as error:
            errors.append(f"{MANIFEST} is not valid JSON: {error}")
            manifest = {}

    if manifest:
        if manifest.get("manifest_version") != MANIFEST_VERSION:
            errors.append(f"manifest_version must be {MANIFEST_VERSION} (rebuild with the current build-linux.sh)")
        commit = manifest.get("git_commit")
        if not isinstance(commit, str) or not COMMIT.fullmatch(commit):
            errors.append("git_commit is missing or is not a full 40-character commit SHA")
        if args.expected_commit and commit != args.expected_commit:
            errors.append(f"built from commit {commit}, expected {args.expected_commit}")
        dirty = manifest.get("source_dirty")
        if not isinstance(dirty, bool):
            errors.append("source_dirty is missing: the source state of the build is unknown")
        elif dirty and not args.allow_dirty:
            errors.append("built from uncommitted or untracked sources (source_dirty=true): it does not correspond to git_commit")
        if manifest.get("tests_skipped") is not False and not args.allow_skipped_tests:
            errors.append("the release was built without its tests (tests_skipped is not false)")
        if manifest.get("pwa_data_mode") != "api":
            errors.append("the PWAs were not built in API mode")
        if not API_URL.fullmatch(str(manifest.get("public_api_url", ""))):
            errors.append("public_api_url is not an https://<host>/api URL")

        entries = {a.get("file"): a for a in manifest.get("artifacts", []) if isinstance(a, dict)}
        if sorted(entries) != sorted(WARS) or len(manifest.get("artifacts", [])) != len(WARS):
            errors.append("the manifest must list exactly the five WARs")
        for war, digest in digests.items():
            entry = entries.get(war, {})
            if entry.get("sha256") != digest:
                errors.append(f"{war}: SHA-256 differs from the manifest (stale or replaced WAR)")
            if entry.get("size_bytes") != os.path.getsize(os.path.join(directory, war)):
                errors.append(f"{war}: size differs from the manifest")

        origin = manifest.get("build_origin")
        ci = manifest.get("ci")
        if origin not in ("ci", "local"):
            errors.append("build_origin must be ci or local")
        elif origin == "ci" and not isinstance(ci, dict):
            errors.append("build_origin is ci but the ci provenance block is missing")
        elif origin == "local" and ci is not None:
            errors.append("build_origin is local but a ci provenance block is present")
        if args.require_ci:
            if origin != "ci" or not isinstance(ci, dict):
                errors.append("a CI-built release is required (build_origin=ci)")
            else:
                if ci.get("sha") != commit:
                    errors.append("ci.sha differs from git_commit")
                if args.ci_run_id and str(ci.get("run_id")) != args.ci_run_id:
                    errors.append(f"built by CI run {ci.get('run_id')}, expected run {args.ci_run_id}")
                if args.repository and ci.get("repository") != args.repository:
                    errors.append(f"built in repository {ci.get('repository')}, expected {args.repository}")
                if args.ref and ci.get("ref") != args.ref:
                    errors.append(f"built from ref {ci.get('ref')}, expected {args.ref}")
                if "/.github/workflows/ci.yml@" not in str(ci.get("workflow_ref", "")):
                    errors.append("not built by .github/workflows/ci.yml")

    if errors:
        for error in errors:
            print(f"verify-release: ERROR: {error}", file=sys.stderr)
        return 1
    ci = manifest.get("ci") or {}
    origin = manifest["build_origin"] + (f" (run {ci.get('run_id')}, {ci.get('ref')})" if ci else "")
    flags = " [DIRTY: not deployable]" if manifest.get("source_dirty") else ""
    print(f"verify-release: OK, commit {manifest['git_commit']}, origin {origin}, "
          f"API {manifest['public_api_url']}, built {manifest.get('built_at')}{flags}")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    w = sub.add_parser("write")
    w.add_argument("dir")
    w.add_argument("--commit", required=True)
    w.add_argument("--source-dirty", type=boolean, required=True)
    w.add_argument("--tests-skipped", type=boolean, required=True)
    w.add_argument("--public-api-url", required=True)
    w.add_argument("--java", required=True)
    w.add_argument("--node", required=True)
    v = sub.add_parser("verify")
    v.add_argument("dir")
    v.add_argument("--expected-commit", default="")
    v.add_argument("--require-ci", action="store_true")
    v.add_argument("--ci-run-id", default="")
    v.add_argument("--repository", default="")
    v.add_argument("--ref", default="")
    v.add_argument("--allow-dirty", action="store_true")
    v.add_argument("--allow-skipped-tests", action="store_true")
    args = parser.parse_args(argv)
    return write(args) if args.command == "write" else verify(args)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
