"""
Module  : tests.test_acl
Auteur  : P2 (intégration HITL), relecture P1
Date    : 2026-12-14
Version : 1.0
Rôle    : moindre privilège des ACL Mosquitto (mosquitto/config) dont dépendent la passerelle
          et l'actionneur : un appareil ne lit que SON topic cmd ; seul l'écouteur interne
          (Node-RED) publie des commandes ; personne n'a de joker « # ».
"""
import os

ACL_DIR = os.path.join(os.path.dirname(__file__), "..", "..", "mosquitto", "config")


def rules(name):
    with open(os.path.join(ACL_DIR, name), encoding="utf-8") as handle:
        return [tuple(line.split()) for line in handle if line.strip() and not line.lstrip().startswith("#")]


def test_devices_write_only_under_their_own_id_and_read_only_their_own_commands():
    acl = rules("acl.devices")
    assert all(rule[0] == "pattern" and "%u" in rule[2] for rule in acl), "chaque règle est liée au compte (%u)"
    reads = [rule[2] for rule in acl if rule[1] == "read"]
    writes = sorted(rule[2] for rule in acl if rule[1] == "write")
    assert reads == ["museum/v1/+/%u/cmd"]
    assert writes == sorted(f"museum/v1/+/%u/{suffix}" for suffix in ("telemetry", "status", "td", "ack"))
    assert not any(rule[1] == "readwrite" or "#" in rule[2] for rule in acl)


def test_internal_listener_reads_device_topics_and_only_writes_commands():
    acl = rules("acl.internal")
    reads = sorted(rule[2] for rule in acl if rule[1] == "read")
    writes = [rule[2] for rule in acl if rule[1] == "write"]
    assert reads == sorted(f"museum/v1/+/+/{suffix}" for suffix in ("telemetry", "status", "td", "ack"))
    assert writes == ["museum/v1/+/+/cmd"]
    assert not any(rule[1] == "readwrite" or "#" in rule[2] for rule in acl)
