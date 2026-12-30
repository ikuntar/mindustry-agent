"""Read-only client for the Mindustry probe data plane.

This is deliberately small: it resolves a DatasetRef to the local probe
discovery file (or MINDUSTRY_DATA_BASE/TOKEN), downloads the immutable map
snapshot, and decodes it into layers. It never writes to the game.
"""

from __future__ import annotations

import json
import os
import struct
import tempfile
import urllib.error
import urllib.request
from dataclasses import dataclass
from typing import Any

try:  # optional; the pure-Python fallback still works
    import numpy as np
except ImportError:  # pragma: no cover
    np = None


def _discovery_path() -> str:
    return os.environ.get(
        "MINDUSTRY_DATA_DISCOVERY",
        os.path.join(tempfile.gettempdir(), "mindustry-agent-probe", "bridge-info.json"),
    )


def _discovery() -> dict[str, Any]:
    try:
        with open(_discovery_path(), encoding="utf-8") as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return {}


def _data_plane_connection() -> tuple[str, str | None]:
    info = _discovery()
    base = os.environ.get("MINDUSTRY_DATA_BASE") or info.get("dataBaseUrl")
    token = os.environ.get("MINDUSTRY_DATA_TOKEN") or info.get("dataToken")
    if not base:
        raise RuntimeError("no data plane base URL; set MINDUSTRY_DATA_BASE or start probe")
    return base, token


def _parse_ndjson(payload: bytes) -> list[dict[str, Any]]:
    return [json.loads(line) for line in payload.decode("utf-8").splitlines() if line.strip()]


def _count_nonzero(layer: Any) -> int:
    if isinstance(layer, list):
        return sum(1 for row in layer for value in row if value != 0)
    return int((layer != 0).sum())


def _count_solid_flags(layer: Any) -> int:
    if isinstance(layer, list):
        return sum(1 for row in layer for value in row if value & 1)
    return int(((layer & 1) != 0).sum())


@dataclass
class DatasetRef:
    ref: str
    kind: str
    revision: int
    manifest: dict[str, Any]


class MapDataset:
    def __init__(self, ref: DatasetRef, width: int, height: int, layers: dict[str, Any]):
        self.ref = ref
        self.width = width
        self.height = height
        self.layers = layers

    def layer(self, name: str):
        if name not in self.layers:
            raise KeyError(f"unknown layer {name!r}; available: {', '.join(self.layers)}")
        return self.layers[name]

    def summary(self) -> dict[str, Any]:
        result: dict[str, Any] = {
            "ref": self.ref.ref,
            "revision": self.ref.revision,
            "width": self.width,
            "height": self.height,
            "layers": list(self.layers),
        }
        if "block_id" in self.layers:
            result["non_air_tiles"] = _count_nonzero(self.layers["block_id"])
        if "solid" in self.layers:
            result["solid_tiles"] = _count_nonzero(self.layers["solid"])
        elif "flags" in self.layers:
            result["solid_tiles"] = _count_solid_flags(self.layers["flags"])
        return result


class EventDataset:
    def __init__(self, ref: DatasetRef, events: list[dict[str, Any]]):
        self.ref = ref
        self.events = events

    def summary(self) -> dict[str, Any]:
        counts: dict[str, int] = {}
        for event in self.events:
            event_type = str(event.get("type", "unknown"))
            counts[event_type] = counts.get(event_type, 0) + 1
        return {"ref": self.ref.ref, "revision": self.ref.revision, "events": len(self.events), "by_type": counts}


def _parse_ref(ref: str) -> tuple[str, str]:
    if not ref.startswith("obs://"):
        raise ValueError(f"unsupported dataset ref: {ref!r}")
    rest = ref[len("obs://") :]
    if rest.startswith("map/"):
        return "map", rest[len("map/") :]
    if rest.startswith("events/"):
        return "events", rest[len("events/") :]
    raise ValueError(f"unsupported dataset ref: {ref!r}")


def _revision_id(value: str) -> str:
    if value.startswith("rev/"):
        return value[len("rev/") :]
    if value == "latest":
        return "current"
    return value


def _request(base: str, token: str | None, path: str) -> bytes:
    request = urllib.request.Request(base.rstrip("/") + path)
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return response.read()
    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", "replace")
        raise RuntimeError(f"data plane HTTP {error.code}: {body}") from error


_MAP_LAYERS: dict[bytes, tuple[str, ...]] = {
    b"MND1": ("block_id", "team", "drop_id", "solid"),
    b"MND2": ("floor_id", "overlay_id", "block_id", "team", "flags", "construction_target_id"),
    b"MND3": (
        "floor_id",
        "overlay_id",
        "block_id",
        "team",
        "rotation",
        "flags",
        "construction_target_id",
    ),
}


def _decode_map(payload: bytes, manifest: dict[str, Any]) -> MapDataset:
    if len(payload) < 16:
        raise RuntimeError("bad map snapshot header")
    magic = payload[:4]
    default_layers = _MAP_LAYERS.get(magic)
    if default_layers is None:
        raise RuntimeError("bad map snapshot header")
    width, height, layer_count = struct.unpack_from("<iii", payload, 4)
    if width < 0 or height < 0:
        raise RuntimeError("bad map snapshot dimensions")
    if layer_count != len(default_layers):
        raise RuntimeError(
            f"map snapshot layer count mismatch for {magic.decode('ascii')}: "
            f"{layer_count} != {len(default_layers)}"
        )
    expected = 16 + width * height * layer_count * 2
    if len(payload) != expected:
        raise RuntimeError(f"map snapshot length mismatch: {len(payload)} != {expected}")
    names = list(manifest.get("schema", {}).get("layers", []))
    if len(names) != layer_count:
        names = list(default_layers)
    if np is not None:
        raw = np.frombuffer(payload, dtype="<i2", count=width * height * layer_count, offset=16)
        layers = {name: raw[index * width * height : (index + 1) * width * height].reshape(height, width)
                  for index, name in enumerate(names)}
    else:
        values = list(struct.unpack_from(f"<{width * height * layer_count}h", payload, 16))
        layers = {}
        for index, name in enumerate(names):
            flat = values[index * width * height : (index + 1) * width * height]
            layers[name] = [flat[row * width : (row + 1) * width] for row in range(height)]
    return MapDataset(
        DatasetRef(
            ref=str(manifest.get("ref", "obs://map/latest")),
            kind="map",
            revision=int(manifest.get("revision", 0)),
            manifest=manifest,
        ),
        width,
        height,
        layers,
    )


def open_dataset(ref: str, format: str | None = None, refresh: bool = False):
    """Open a map or event snapshot described by a DatasetRef."""
    kind, remainder = _parse_ref(ref)
    base, token = _data_plane_connection()
    revision = _revision_id(remainder)

    if kind == "map":
        fmt = format if format is not None else "raw-v3"
        query = f"?format={fmt}"
        if refresh:
            query += "&refresh=1"
        manifest_bytes = _request(base, token, f"/manifest/{revision}{query}")
        manifest = json.loads(manifest_bytes.decode("utf-8"))
        actual_revision = manifest.get("revision", revision)
        payload = _request(base, token, f"/map/{actual_revision}{query}")
        return _decode_map(payload, manifest)

    payload = _request(base, token, f"/events/{revision}")
    events = _parse_ndjson(payload)
    actual_revision = max((int(event.get("id", 0)) for event in events), default=0)
    return EventDataset(
        DatasetRef(ref=ref, kind="events", revision=actual_revision, manifest={}),
        events,
    )


def open_buildings(revision: str = "latest") -> list[dict[str, Any]]:
    base, token = _data_plane_connection()
    return _parse_ndjson(_request(base, token, f"/buildings/{revision}"))


def open_units(revision: str = "latest") -> list[dict[str, Any]]:
    base, token = _data_plane_connection()
    return _parse_ndjson(_request(base, token, f"/units/{revision}"))


def open_content() -> dict[str, Any]:
    base, token = _data_plane_connection()
    payload = _request(base, token, "/content")
    return json.loads(payload.decode("utf-8"))


__all__ = [
    "DatasetRef",
    "MapDataset",
    "EventDataset",
    "open_dataset",
    "open_buildings",
    "open_units",
    "open_content",
]
