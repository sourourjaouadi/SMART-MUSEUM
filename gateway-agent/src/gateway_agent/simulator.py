"""
Module  : gateway_agent.simulator
Auteur  : P1 (passerelle, MQTT, Node-RED)
Date    : 2026-11-01
Version : 1.0
Rôle    : capteur simulé pour la 2e zone et pour les tests (tâche A8).
          Marche aléatoire bornée dans les plages de validation du backend.
"""

from __future__ import annotations

import random
from typing import Dict, Mapping, Optional, Protocol


class Environment(Protocol):
    """Déplace les valeurs centrales avant chaque lecture (scénario, climatisation simulée)."""

    def adjust(self, centre: Dict[str, float]) -> None:
        ...


class SimulatedSensor:
    """Les valeurs restent dans les plages de validation du backend."""

    BOUNDS = {
        "temperature": (-40.0, 85.0),
        "humidity": (0.0, 100.0),
        "pressure": (300.0, 1100.0),
    }

    def __init__(
        self,
        seed: int | None = None,
        environment: Optional[Environment] = None,
        initial_readings: Optional[Mapping[str, float]] = None,
    ) -> None:
        self._rng = random.Random(seed)
        self._environment = environment
        self._state = {"temperature": 21.0, "humidity": 48.0, "pressure": 1013.0}
        if initial_readings:
            for prop, value in initial_readings.items():
                if prop not in self._state:
                    raise ValueError(f"propriété initiale inconnue : {prop}")
                low, high = self.BOUNDS[prop]
                number = float(value)
                if not low <= number <= high:
                    raise ValueError(f"valeur initiale hors plage pour {prop}")
                self._state[prop] = number
        self._step = {"temperature": 0.15, "humidity": 0.6, "pressure": 0.4}
        self._centre = dict(self._state)

    def read(self) -> Dict[str, float]:
        if self._environment is not None:
            self._environment.adjust(self._centre)
        for prop, value in self._state.items():
            drift = (self._centre[prop] - value) * 0.05  # rappel vers la valeur centrale
            value += drift + self._rng.uniform(-self._step[prop], self._step[prop])
            low, high = self.BOUNDS[prop]
            self._state[prop] = min(max(value, low), high)
        return dict(self._state)

    def close(self) -> None:
        pass
