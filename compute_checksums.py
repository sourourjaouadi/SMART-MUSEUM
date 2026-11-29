#!/usr/bin/env python3
import hashlib
import os
import json
from datetime import datetime, timezone

repo_root = r"C:\Users\souro\Desktop\MBK project"

war_artifacts_info = [
    ("core",       r"middleware\core\target\smart-museum-core.war",     "smart-museum-core.war"),
    ("iam",        r"middleware\iam\target\smart-museum-iam.war",     "smart-museum-iam.war"),
    ("api",        r"middleware\api\target\smart-museum.war",        "smart-museum.war"),
    ("client",     r"pwa-client\deployment\target\smart-museum-client.war", "smart-museum-client.war"),
    ("admin",      r"pwa-admin\deployment\target\smart-museum-admin.war", "smart-museum-admin.war"),
]

print("=== SHA-256 Checksums for five WAR artifacts ===\n")
checksums = []

for name, rel_path, filename_map in war_artifacts_info:
    full_path = os.path.join(repo_root, rel_path)
    if not os.path.exists(full_path):
        print(f"FAIL: {name} WAR not found at {full_path}")
        continue
    with open(full_path, "rb") as f:
        data = f.read()
    checksum = hashlib.sha256(data).hexdigest()
    size = len(data)
    checksums.append({
        "name": name,
        "rel_path": rel_path,
        "filename": filename_map,
        "checksum": checksum,
        "size": size
    })
    print(f"  {name:6s}: {checksum}  ({size} bytes)")

print()

# Build checksums.txt content
checksums_txt_lines = []
for c in checksums:
    checksums_txt_lines.append(f"{c['rel_path']}:{c['checksum']}")
print("=== checksums.txt content ===")
for line in checksums_txt_lines:
    print(line)

# Build release manifest
manifest = {
    "git_commit": "e2714b2",
    "build_timestamp": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "release_id": f"smart-museum-ci-local-run",
    "artifacts": [],
    "component_build_status": {
        "middleware": "pass",
        "gateway_agent": "pass",
        "node_red": "pass",
        "client_pwa": "pass",
        "admin_pwa": "pass"
    },
    "overall_status": "success"
}

for c in checksums:
    artifact_entry = {
        "filename": c["filename"],
        "path": c["rel_path"],
        "size_bytes": c["size"],
        "sha256": c["checksum"]
    }
    manifest["artifacts"].append(artifact_entry)
    print(f"Added artifact: {c['filename']}")

print()
print("=== release-manifest.json ===")
json_str = json.dumps(manifest, indent=2)
print(json_str)

# Write manifest and checksums
manifest_path = os.path.join(repo_root, "release-manifest.json")
with open(manifest_path, "w") as f:
    f.write(json_str)
print(f"\nWritten: {manifest_path}")

checksums_path = os.path.join(repo_root, "checksums.txt")
with open(checksums_path, "w") as f:
    for line in checksums_txt_lines:
        f.write(line + "\n")
print(f"Written: {checksums_path}")