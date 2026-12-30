"""Smoke tests for the probe read-only data plane."""

import json
import os
import struct
import tempfile
import unittest
import urllib.error
import urllib.request
from unittest import mock

import mindustry_data
from mindustry_data import (
    EventDataset,
    MapDataset,
    _decode_map,
    open_buildings,
    open_content,
    open_dataset,
    open_units,
)


def _discovery():
    path = os.environ.get(
        "MINDUSTRY_DATA_DISCOVERY",
        os.path.join(tempfile.gettempdir(), "mindustry-agent-probe", "bridge-info.json"),
    )
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def _map_payload(magic, width, height, layers):
    values = [value for layer in layers for value in layer]
    return magic + struct.pack("<iii", width, height, len(layers)) + struct.pack(f"<{len(values)}h", *values)


def _rows(layer):
    return layer.tolist() if hasattr(layer, "tolist") else [list(row) for row in layer]


class DecodeMapUnitTest(unittest.TestCase):
    def test_decode_mnd1_and_summary(self):
        payload = _map_payload(
            b"MND1",
            3,
            2,
            [
                [0, 1, 2, 0, 3, 0],
                [0, 1, 1, 0, 0, 2],
                [0, 1, 2, 3, 0, 4],
                [0, 1, 1, 0, 1, 0],
            ],
        )
        dataset = _decode_map(payload, {"ref": "obs://map/rev/1", "revision": 1})
        self.assertIsInstance(dataset, MapDataset)
        self.assertEqual(list(dataset.layers), ["block_id", "team", "drop_id", "solid"])
        self.assertEqual((dataset.width, dataset.height), (3, 2))
        self.assertEqual(dataset.ref.ref, "obs://map/rev/1")
        self.assertEqual(dataset.ref.revision, 1)
        self.assertEqual(_rows(dataset.layer("block_id")), [[0, 1, 2], [0, 3, 0]])
        summary = dataset.summary()
        self.assertEqual(summary["non_air_tiles"], 3)
        self.assertEqual(summary["solid_tiles"], 3)
        self.assertEqual(summary["layers"], ["block_id", "team", "drop_id", "solid"])

    def test_decode_mnd2_and_summary(self):
        payload = _map_payload(
            b"MND2",
            3,
            2,
            [
                [0, 1, 2, 0, 1, 2],
                [0, 0, 1, 0, 0, 0],
                [0, 4, 0, 5, 0, 6],
                [1, 0, 1, 0, 1, 0],
                [1, 2, 3, 0, 4, 5],
                [-1, 0, 0, 7, 0, -1],
            ],
        )
        dataset = _decode_map(payload, {"ref": "obs://map/rev/2", "revision": 2})
        self.assertIsInstance(dataset, MapDataset)
        self.assertEqual(
            list(dataset.layers),
            ["floor_id", "overlay_id", "block_id", "team", "flags", "construction_target_id"],
        )
        self.assertEqual(_rows(dataset.layer("block_id")), [[0, 4, 0], [5, 0, 6]])
        self.assertEqual(_rows(dataset.layer("construction_target_id")), [[-1, 0, 0], [7, 0, -1]])
        summary = dataset.summary()
        self.assertEqual(summary["non_air_tiles"], 3)
        self.assertEqual(summary["solid_tiles"], 3)

    def test_decode_mnd3_and_summary(self):
        payload = _map_payload(
            b"MND3",
            3,
            2,
            [
                [0, 1, 2, 0, 1, 2],
                [0, 0, 1, 0, 0, 0],
                [0, 7, 8, 0, 9, 0],
                [0, 1, 0, 1, 0, 1],
                [-1, 0, 3, 2, -1, 1],
                [2, 1, 2, 0, 3, 4],
                [0, 1, 0, 0, 2, 0],
            ],
        )
        dataset = _decode_map(payload, {"ref": "obs://map/rev/3", "revision": 3})
        self.assertIsInstance(dataset, MapDataset)
        self.assertEqual(
            list(dataset.layers),
            ["floor_id", "overlay_id", "block_id", "team", "rotation", "flags", "construction_target_id"],
        )
        self.assertEqual(_rows(dataset.layer("block_id")), [[0, 7, 8], [0, 9, 0]])
        self.assertEqual(_rows(dataset.layer("rotation")), [[-1, 0, 3], [2, -1, 1]])
        summary = dataset.summary()
        self.assertEqual(summary["non_air_tiles"], 3)
        self.assertEqual(summary["solid_tiles"], 2)

    def test_decode_map_pure_python_fallback(self):
        payload = _map_payload(
            b"MND3",
            3,
            2,
            [
                [0, 1, 2, 0, 1, 2],
                [0, 0, 1, 0, 0, 0],
                [0, 7, 8, 0, 9, 0],
                [0, 1, 0, 1, 0, 1],
                [-1, 0, 3, 2, -1, 1],
                [2, 1, 2, 0, 3, 4],
                [0, 1, 0, 0, 2, 0],
            ],
        )
        with mock.patch.object(mindustry_data, "np", None):
            dataset = _decode_map(payload, {})
            self.assertIsInstance(dataset.layer("rotation"), list)
            self.assertEqual(dataset.layer("rotation"), [[-1, 0, 3], [2, -1, 1]])
            summary = dataset.summary()
        self.assertEqual(summary["non_air_tiles"], 3)
        self.assertEqual(summary["solid_tiles"], 2)


class OpenDatasetRequestUnitTest(unittest.TestCase):
    def _open_map(self, ref, format=None, refresh=False):
        paths = []
        layouts = {
            "raw-v1": (b"MND1", 4),
            "raw-v2": (b"MND2", 6),
            "raw-v3": (b"MND3", 7),
        }
        fmt = format if format is not None else "raw-v3"
        magic, layer_count = layouts[fmt]
        payload = _map_payload(magic, 1, 1, [[0] for _ in range(layer_count)])
        manifest = json.dumps({"ref": "obs://map/rev/7", "revision": 7}).encode("utf-8")

        def fake_request(base, token, path):
            paths.append(path)
            return manifest if path.startswith("/manifest/") else payload

        with (
            mock.patch.object(
                mindustry_data,
                "_discovery",
                return_value={"dataBaseUrl": "http://data", "dataToken": "token"},
            ),
            mock.patch.object(mindustry_data, "_request", side_effect=fake_request),
            mock.patch.dict(os.environ, {"MINDUSTRY_DATA_BASE": "", "MINDUSTRY_DATA_TOKEN": ""}),
        ):
            dataset = open_dataset(ref, format=format, refresh=refresh)
        return dataset, paths

    def test_default_map_format_is_raw_v3(self):
        dataset, paths = self._open_map("obs://map/latest")
        self.assertEqual(paths, ["/manifest/current?format=raw-v3", "/map/7?format=raw-v3"])
        self.assertIn("rotation", dataset.layers)

    def test_explicit_format_and_refresh_are_forwarded(self):
        dataset, paths = self._open_map("obs://map/rev/7", format="raw-v2", refresh=True)
        self.assertEqual(
            paths,
            ["/manifest/7?format=raw-v2&refresh=1", "/map/7?format=raw-v2&refresh=1"],
        )
        self.assertEqual(
            list(dataset.layers),
            ["floor_id", "overlay_id", "block_id", "team", "flags", "construction_target_id"],
        )


class OpenHelpersUnitTest(unittest.TestCase):
    def test_ndjson_and_content_helpers(self):
        paths = []

        def fake_request(base, token, path):
            paths.append(path)
            if path == "/buildings/latest":
                return b'{"id": 1}\n\n{"id": 2}\n'
            if path == "/units/latest":
                return b'{"id": 3}\n'
            if path == "/content":
                return json.dumps({"blocks": [], "items": []}).encode("utf-8")
            raise AssertionError(f"unexpected path: {path}")

        with (
            mock.patch.object(
                mindustry_data,
                "_discovery",
                return_value={"dataBaseUrl": "http://data", "dataToken": "token"},
            ),
            mock.patch.object(mindustry_data, "_request", side_effect=fake_request),
            mock.patch.dict(os.environ, {"MINDUSTRY_DATA_BASE": "", "MINDUSTRY_DATA_TOKEN": ""}),
        ):
            buildings = open_buildings()
            units = open_units()
            content = open_content()
        self.assertEqual(buildings, [{"id": 1}, {"id": 2}])
        self.assertEqual(units, [{"id": 3}])
        self.assertEqual(content, {"blocks": [], "items": []})
        self.assertEqual(paths, ["/buildings/latest", "/units/latest", "/content"])


class DataPlaneTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        try:
            cls.info = _discovery()
            cls.base = cls.info["dataBaseUrl"].rstrip("/")
            cls.token = cls.info["dataToken"]
            request = urllib.request.Request(cls.base + "/manifest/current")
            request.add_header("Authorization", f"Bearer {cls.token}")
            urllib.request.urlopen(request, timeout=2).close()
        except (OSError, KeyError, urllib.error.URLError) as error:
            raise unittest.SkipTest(f"data plane is not running: {error}") from error

    def _request(self, path, method="GET", auth=True):
        request = urllib.request.Request(self.base + path, method=method)
        if auth:
            request.add_header("Authorization", f"Bearer {self.token}")
        return urllib.request.urlopen(request, timeout=10)

    def test_map_dataset_decodes(self):
        dataset = open_dataset("obs://map/latest")
        if not isinstance(dataset, MapDataset):
            self.fail("expected a map dataset")
        self.assertGreater(dataset.width, 0)
        self.assertGreater(dataset.height, 0)
        self.assertEqual(
            list(dataset.layers),
            [
                "floor_id",
                "overlay_id",
                "block_id",
                "team",
                "rotation",
                "flags",
                "construction_target_id",
            ],
        )
        summary = dataset.summary()
        self.assertIn("non_air_tiles", summary)
        self.assertIn("solid_tiles", summary)

        legacy = open_dataset("obs://map/latest", format="raw-v1")
        if not isinstance(legacy, MapDataset):
            self.fail("expected a map dataset")
        self.assertEqual(list(legacy.layers), ["block_id", "team", "drop_id", "solid"])
        self.assertIn("solid_tiles", legacy.summary())

    def test_raw_v3_manifest(self):
        manifest = json.loads(self._request("/manifest/current?format=raw-v3").read())
        self.assertEqual(manifest.get("format"), "raw-v3")
        schema = manifest.get("schema", {})
        self.assertIsInstance(schema.get("floorMeta"), dict)
        self.assertIsInstance(schema.get("blockMeta"), dict)
        self.assertGreater(len(schema["floorMeta"]), 0)
        self.assertGreater(len(schema["blockMeta"]), 0)

    def test_map_binary_header_and_read_only(self):
        manifest = json.loads(self._request("/manifest/current?format=raw-v3").read())
        revision = manifest["revision"]
        with self._request(f"/map/{revision}?format=raw-v3") as response:
            payload = response.read()
            self.assertEqual(response.status, 200)
        self.assertEqual(payload[:4], b"MND3")
        width, height, layers = struct.unpack_from("<iii", payload, 4)
        self.assertEqual(layers, 7)
        self.assertEqual(len(payload), 16 + width * height * layers * 2)

        with self._request(f"/map/{revision}/chunk/0/0?format=raw-v3") as response:
            chunk = response.read()
        self.assertEqual(chunk[:4], b"MNC3")
        chunk_width, chunk_height, chunk_layers = struct.unpack_from("<iii", chunk, 12)
        self.assertEqual(chunk_layers, 7)
        self.assertGreater(chunk_width, 0)
        self.assertGreater(chunk_height, 0)
        self.assertEqual(len(chunk), 24 + chunk_width * chunk_height * chunk_layers * 2)

        request = urllib.request.Request(self.base + f"/map/{revision}?format=raw-v3")
        request.add_header("Authorization", f"Bearer {self.token}")
        request.add_header("Range", "bytes=0-15")
        with urllib.request.urlopen(request, timeout=10) as response:
            ranged = response.read()
            self.assertEqual(response.status, 206)
            self.assertEqual(response.headers.get("Content-Range"), f"bytes 0-15/{len(payload)}")
        self.assertEqual(ranged, payload[:16])

        try:
            self._request(f"/map/{revision}?format=raw-v3", auth=False)
        except urllib.error.HTTPError as error:
            self.assertEqual(error.code, 401)
        else:
            self.fail("unauthorized data-plane read unexpectedly succeeded")

        try:
            self._request(f"/map/{revision}?format=raw-v3", method="POST")
        except urllib.error.HTTPError as error:
            self.assertEqual(error.code, 405)
        else:
            self.fail("write method unexpectedly succeeded")

    def test_raw_v1_backward_compatibility(self):
        manifest = json.loads(self._request("/manifest/current?format=raw-v1").read())
        self.assertEqual(manifest.get("format"), "raw-v1")
        revision = manifest["revision"]
        with self._request(f"/map/{revision}?format=raw-v1") as response:
            payload = response.read()
            self.assertEqual(response.status, 200)
        self.assertEqual(payload[:4], b"MND1")
        width, height, layers = struct.unpack_from("<iii", payload, 4)
        self.assertEqual(layers, 4)
        self.assertEqual(len(payload), 16 + width * height * layers * 2)

        with self._request(f"/map/{revision}/chunk/0/0?format=raw-v1") as response:
            chunk = response.read()
        self.assertEqual(chunk[:4], b"MNC1")
        chunk_width, chunk_height, chunk_layers = struct.unpack_from("<iii", chunk, 12)
        self.assertEqual(chunk_layers, 4)
        self.assertEqual(len(chunk), 24 + chunk_width * chunk_height * chunk_layers * 2)

    def test_buildings_and_units_endpoints(self):
        buildings = open_buildings()
        self.assertIsInstance(buildings, list)
        self.assertTrue(all(isinstance(item, dict) for item in buildings))
        units = open_units()
        self.assertIsInstance(units, list)
        self.assertTrue(all(isinstance(item, dict) for item in units))
        for endpoint in ("/buildings/latest", "/units/latest"):
            with self._request(endpoint) as response:
                raw = response.read()
                self.assertEqual(response.status, 200)
                self.assertIn("application/x-ndjson", response.headers.get("Content-Type", ""))
            lines = [line for line in raw.decode("utf-8").splitlines() if line]
            self.assertTrue(all(isinstance(json.loads(line), dict) for line in lines))

    def test_content_endpoint(self):
        content = open_content()
        self.assertIsInstance(content, dict)
        self.assertIn("blocks", content)
        with self._request("/content") as response:
            body = json.loads(response.read())
            self.assertEqual(response.status, 200)
            self.assertIn("application/json", response.headers.get("Content-Type", ""))
        self.assertIsInstance(body, dict)
        self.assertIn("blocks", body)


        dataset = open_dataset("obs://events/latest")
        if not isinstance(dataset, EventDataset):
            self.fail("expected an event dataset")
        self.assertGreaterEqual(dataset.ref.revision, 0)
        self.assertIsInstance(dataset.events, list)

        with self._request(f"/events/{dataset.ref.revision}/page/0?limit=1") as response:
            page = [line for line in response.read().decode().splitlines() if line]
            self.assertEqual(response.status, 200)
            self.assertLessEqual(len(page), 1)
            self.assertIn("X-Next-Cursor", response.headers)
        if dataset.events:
            self.assertEqual(len(page), 1)
            self.assertEqual(json.loads(page[0])["id"], dataset.events[0]["id"])


if __name__ == "__main__":
    unittest.main()
