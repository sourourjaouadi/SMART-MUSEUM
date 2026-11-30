#!/usr/bin/env python3
"""Static checks of the GitHub Actions workflows (needs PyYAML):

    python3 deployment/tests/check_workflows.py

Every workflow parses, declares top-level permissions, pins actions to a version, has valid
"needs", and does not use pull_request_target. The release artifact contract holds:
  ci.yml      uploads build/release/ as smart-museum-ci-${{ github.run_id }} and re-verifies it;
  deploy.yml  is workflow_dispatch only, read-only permissions, no secret, downloads
              smart-museum-ci-${{ inputs.ci_run_id }} from that run and verifies it with --require-ci,
              and only accepts push runs of ci.yml on main from this repository.
"""
import glob
import os
import re
import sys

import yaml

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
errors = []


def error(workflow, message):
    errors.append(f"{workflow}: {message}")


def triggers(doc):
    # PyYAML (YAML 1.1) reads the key "on" as the boolean True.
    value = doc.get("on", doc.get(True))
    if isinstance(value, str):
        return {value: None}
    if isinstance(value, list):
        return {v: None for v in value}
    return value or {}


def steps(doc):
    for job_id, job in (doc.get("jobs") or {}).items():
        for step in job.get("steps") or []:
            yield job_id, step


workflows = {}
for path in sorted(glob.glob(os.path.join(ROOT, ".github", "workflows", "*.yml"))):
    name = os.path.basename(path)
    try:
        with open(path, encoding="utf-8") as stream:
            doc = yaml.safe_load(stream)
    except yaml.YAMLError as e:
        error(name, f"invalid YAML: {e}")
        continue
    workflows[name] = doc
    if not isinstance(doc, dict) or not doc.get("jobs") or not triggers(doc):
        error(name, "must define 'on' and 'jobs'")
        continue
    if "permissions" not in doc:
        error(name, "top-level permissions must be declared (least privilege)")
    if "pull_request_target" in triggers(doc):
        error(name, "pull_request_target is not allowed")
    jobs = doc["jobs"]
    for job_id, job in jobs.items():
        needs = job.get("needs") or []
        for need in [needs] if isinstance(needs, str) else needs:
            if need not in jobs:
                error(name, f"job {job_id} needs unknown job {need}")
        if not job.get("runs-on"):
            error(name, f"job {job_id} has no runs-on")
    for job_id, step in steps(doc):
        uses = step.get("uses")
        if uses and not re.fullmatch(r"[\w.-]+/[\w./-]+@[\w.-]+", uses):
            error(name, f"job {job_id}: action {uses} must be pinned to a version")
        if not uses and "run" not in step:
            error(name, f"job {job_id}: a step needs 'uses' or 'run'")

ci, deploy = workflows.get("ci.yml"), workflows.get("deploy.yml")
if not ci or not deploy:
    error("workflows", "ci.yml and deploy.yml are required")
else:
    uploads = [(j, s) for j, s in steps(ci) if str(s.get("uses", "")).startswith("actions/upload-artifact@")]
    release = [(j, s) for j, s in uploads if s.get("with", {}).get("name") == "smart-museum-ci-${{ github.run_id }}"]
    if len(release) != 1 or str(release[0][1]["with"].get("path", "")).strip() != "build/release/":
        error("ci.yml", "must upload build/release/ exactly once as smart-museum-ci-${{ github.run_id }}")
    elif release[0][1]["with"].get("if-no-files-found") != "error":
        error("ci.yml", "the release upload must fail when files are missing (if-no-files-found: error)")
    ci_text = open(os.path.join(ROOT, ".github", "workflows", "ci.yml"), encoding="utf-8").read()
    if ci_text.count("verify-release.sh --require-ci") < 2:
        error("ci.yml", "the release must be verified with --require-ci before upload and after download")
    for job_id, step in steps(ci):
        if re.search(r"deploy-linux\.sh|deploy-wars\.sh|\bssh\b|\bscp\b", str(step.get("run", ""))):
            error("ci.yml", f"job {job_id} must not deploy (CI never deploys)")

    if set(triggers(deploy)) != {"workflow_dispatch"}:
        error("deploy.yml", "must be triggered by workflow_dispatch only")
    perms = deploy.get("permissions") or {}
    if any(v != "read" for v in perms.values()) or set(perms) - {"contents", "actions"}:
        error("deploy.yml", f"permissions must be read-only contents/actions, found {perms}")
    deploy_text = open(os.path.join(ROOT, ".github", "workflows", "deploy.yml"), encoding="utf-8").read()
    if "secrets." in deploy_text:
        error("deploy.yml", "must not use secrets before M6")
    downloads = [s for _, s in steps(deploy) if str(s.get("uses", "")).startswith("actions/download-artifact@")]
    if len(downloads) != 1 or downloads[0].get("with", {}).get("name") != "smart-museum-ci-${{ inputs.ci_run_id }}" \
            or downloads[0]["with"].get("run-id") != "${{ inputs.ci_run_id }}":
        error("deploy.yml", "must download smart-museum-ci-${{ inputs.ci_run_id }} with run-id ${{ inputs.ci_run_id }}")
    for needle, why in [
        ("--require-ci", "verify with --require-ci"),
        ('"$event" != "push"', "accept push runs only"),
        ('"$branch" != "main"', "accept runs on main only"),
        ('"$head_repo" != "$GITHUB_REPOSITORY"', "refuse runs from forks"),
        (".github/workflows/ci.yml", "accept ci.yml runs only"),
    ]:
        if needle not in deploy_text:
            error("deploy.yml", f"must {why} (missing: {needle})")
    if re.search(r"^\s*(ssh|scp|rsync)\s", deploy_text, re.MULTILINE):
        error("deploy.yml", "SSH deployment belongs to M6")

for message in errors:
    print(f"check-workflows: ERROR: {message}", file=sys.stderr)
if errors:
    sys.exit(1)
print(f"check-workflows: OK ({', '.join(sorted(workflows))})")
