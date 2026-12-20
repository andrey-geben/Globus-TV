#!/usr/bin/env python3
"""Build compact, projected vector geography for the Compose startup globe.

Sources (stored in tools/geodata for reproducibility):
  * Natural Earth 1:110m admin-0 countries — public domain:
    https://www.naturalearthdata.com/about/terms-of-use/
  * historical-basemaps world_1960.geojson — the period USSR outline:
    https://github.com/aourednik/historical-basemaps

The globe is an orthographic projection centred on northern Eurasia
(55°N, 70°E). Only the Northern Hemisphere (latitude >= 0) is kept. Output is
normalised to a unit disk and written as self-contained Kotlin FloatArrays;
no GIS library or data file is needed at runtime/APK.

Build-time dependency: pip install shapely
Run: python tools/generate_globe_map.py
"""
from __future__ import annotations

import json
import math
import base64
import struct
from pathlib import Path

from shapely.geometry import box, shape
from shapely.ops import unary_union

ROOT = Path(__file__).resolve().parents[1]
GEO = ROOT / "tools" / "geodata"
NE_PATH = GEO / "ne_110m_admin_0_countries.geojson"
HIST_PATH = GEO / "world_1960.geojson"
OUT = ROOT / "app/src/main/java/ru/andreygeben/vhssatclient/ui/GlobeMapData.kt"

CENTER_LAT = 55.0
CENTER_LON = 70.0
SIMPLIFY_DEG = 0.12
MIN_WORLD_AREA = 0.12


def polys(geom):
    if geom.is_empty:
        return []
    if geom.geom_type == "Polygon":
        return [geom]
    if geom.geom_type == "MultiPolygon":
        return list(geom.geoms)
    if geom.geom_type == "GeometryCollection":
        return [p for g in geom.geoms for p in polys(g)]
    return []


def project(lat: float, lon: float) -> tuple[float, float] | None:
    """Orthographic projection -> normalised screen coords (+y down)."""
    phi = math.radians(lat)
    lam = math.radians(lon)
    phi0 = math.radians(CENTER_LAT)
    dlam = lam - math.radians(CENTER_LON)
    cos_c = math.sin(phi0) * math.sin(phi) + math.cos(phi0) * math.cos(phi) * math.cos(dlam)
    if cos_c <= 0.002:
        return None
    x = math.cos(phi) * math.sin(dlam)
    y = -(math.cos(phi0) * math.sin(phi) - math.sin(phi0) * math.cos(phi) * math.cos(dlam))
    return x, y


def circles(geom) -> list[list[tuple[float, float]]]:
    """Projected visible chains, split wherever geometry crosses the horizon."""
    result: list[list[tuple[float, float]]] = []
    for poly in polys(geom):
        if poly.area < MIN_WORLD_AREA:
            continue
        chain: list[tuple[float, float]] = []
        for lon, lat in poly.exterior.coords:
            q = project(lat, lon)
            if q is None:
                if len(chain) >= 3:
                    result.append(chain)
                chain = []
            else:
                chain.append(q)
        if len(chain) >= 3:
            result.append(chain)
    return result


def numeric_chains(geom) -> list[list[tuple[float, float]]]:
    return [ring for ring in circles(geom) if len(ring) >= 3]


def format_chains(raw_name: str, name: str, chains) -> str:
    rows = []
    for chain in chains:
        flat = [v for pair in chain for v in pair]
        encoded = base64.b64encode(struct.pack("<" + "f" * len(flat), *flat)).decode("ascii")
        rows.append(f'        "{encoded}",')
    return (
        f"    private val {raw_name}: List<String> = listOf(\n"
        + "\n".join(rows)
        + f"\n    )\n    val {name}: List<FloatArray> = {raw_name}.map(::decode)\n"
    )


def graticule() -> tuple[list[list[tuple[float, float]]], list[tuple[float, float]]]:
    lines = []
    for lat in (15, 30, 45, 60, 75):
        chain = []
        for lon2 in range(-360, 361):
            p = project(lat, lon2 / 2)
            if p is None:
                if len(chain) > 1:
                    lines.append(chain)
                chain = []
            else:
                chain.append(p)
        if len(chain) > 1:
            lines.append(chain)
    for lon in range(-180, 181, 30):
        chain = []
        for lat2 in range(0, 181):
            p = project(lat2 / 2, lon)
            if p is None:
                if len(chain) > 1:
                    lines.append(chain)
                chain = []
            else:
                chain.append(p)
        if len(chain) > 1:
            lines.append(chain)
    equator = []
    for lon2 in range(-360, 361):
        p = project(0, lon2 / 2)
        if p is None:
            continue
        equator.append(p)
    return lines, equator


def main():
    GEO.mkdir(parents=True, exist_ok=True)
    if not NE_PATH.exists() or not HIST_PATH.exists():
        raise SystemExit("Place Natural Earth and historical-basemaps GeoJSON in tools/geodata first")
    world = json.loads(NE_PATH.read_text(encoding="utf-8"))
    hist = json.loads(HIST_PATH.read_text(encoding="utf-8"))
    northern = box(-180, 0, 180, 90)

    land = []
    eurasia = []
    for feature in world["features"]:
        props = feature["properties"]
        if props.get("ADMIN") == "Antarctica":
            continue
        geom = shape(feature["geometry"])
        land.append(geom)
        if props.get("CONTINENT") in ("Europe", "Asia"):
            eurasia.append(geom)
    all_north = unary_union(land).intersection(northern)
    eurasia_north = unary_union(eurasia).intersection(northern)
    other_north = all_north.difference(eurasia_north)
    ussr_feature = next(f for f in hist["features"] if f["properties"].get("NAME") == "USSR")
    ussr = shape(ussr_feature["geometry"]).intersection(northern)

    eurasia_s = numeric_chains(eurasia_north.simplify(SIMPLIFY_DEG, preserve_topology=True))
    other_s = numeric_chains(other_north.simplify(SIMPLIFY_DEG, preserve_topology=True))
    ussr_s = numeric_chains(ussr.simplify(SIMPLIFY_DEG, preserve_topology=True))
    grid, equator = graticule()
    total = sum(len(c) for c in eurasia_s + other_s + ussr_s)
    print("chains eurasia/other/ussr:", len(eurasia_s), len(other_s), len(ussr_s))
    print("projected points:", total, "graticule lines:", len(grid), "equator:", len(equator))
    header = '''package ru.andreygeben.vhssatclient.ui

import android.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GENERATED by tools/generate_globe_map.py — do not edit by hand.
 * Orthographic view centred at 55°N 70°E, northern latitudes only (>= 0°),
 * normalised to the unit globe disk (+y is down). Eurasia/other land come from
 * Natural Earth 1:110m (public domain). The amber former-USSR outline is the
 * historical 1960 boundary from github.com/aourednik/historical-basemaps.
 * Only vector coordinates live in the APK: no map tiles, no network/GIS libs.
 */
internal object GlobeMapData {
    // Coordinates are packed as little-endian Float32 and Base64-encoded. This
    // keeps the generated bytecode tiny (one vararg per map would exceed the
    // JVM 64KB method limit) and decoding happens only once in remember {}.
    private fun decode(packed: String): FloatArray {
        val bytes = Base64.decode(packed, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
'''
    body = header
    body += format_chains("otherRaw", "otherNorthernLand", other_s)
    body += format_chains("eurasiaRaw", "eurasia", eurasia_s)
    body += format_chains("ussrRaw", "ussrOutline", ussr_s)
    body += format_chains("graticuleRaw", "graticule", grid)
    flat_eq = [v for pair in equator for v in pair]
    eq = base64.b64encode(struct.pack("<" + "f" * len(flat_eq), *flat_eq)).decode("ascii")
    body += f'    val equator: FloatArray = decode("{eq}")\n'
    body += "}\n"
    OUT.write_text(body, encoding="utf-8", newline="\n")
    print("wrote", OUT, OUT.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
