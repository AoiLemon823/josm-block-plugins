import readline from 'node:readline';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  readPack,
  placeTemplate,
  createSeededRandom,
  insetRing,
  polygonArea,
  polygonCentroid,
  bounds,
  selfIntersects,
} from './src/building/src/index.mjs';
import polygonClipping from './src/building/src/vendor/polygon-clipping.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DATA_ROOT = path.join(__dirname, 'src', 'building', 'data');

const PACK_STYLES = new Set([
  'china',
  'japan',
  'europe',
  'north-america',
  'global-mixed-residential',
  'global-commercial',
  'global-office',
  'global-industrial',
]);

const VALID_STYLES = new Set([
  ...PACK_STYLES,
  'china-urban-village',
  'china-old-town',
]);

const DEFAULT_BUILDING_BY_STYLE = Object.freeze({
  china: 'residential',
  'china-urban-village': 'apartments',
  'china-old-town': 'residential',
  japan: 'residential',
  europe: 'apartments',
  'north-america': 'residential',
  'global-mixed-residential': 'apartments',
  'global-commercial': 'commercial',
  'global-office': 'office',
  'global-industrial': 'industrial',
});

const STANDARD_FLOOR_HEIGHT_BY_STYLE = Object.freeze({
  china: 3.0,
  'china-urban-village': 3.1,
  'china-old-town': 3.1,
  japan: 2.95,
  europe: 3.35,
  'north-america': 3.1,
  'global-mixed-residential': 3.05,
  'global-commercial': 4.2,
  'global-office': 4.2,
  'global-industrial': 6.0,
});

const ALLOWED_TAG_KEYS = new Set([
  'building',
  'building:levels',
  'height',
  'min_height',
  'building:min_level',
  'roof:shape',
  'roof:levels',
]);

const packCache = new Map();

function resolveBasePackName(style) {
  if (style === 'china-urban-village' || style === 'china-old-town') {
    return 'japan';
  }
  return PACK_STYLES.has(style) ? style : 'china';
}

async function getPack(style) {
  const packName = resolveBasePackName(style);
  let pack = packCache.get(packName);
  if (!pack) {
    const packPath = path.join(DATA_ROOT, packName, 'templates-v1.ogb.br');
    pack = await readPack(packPath, { prepare: true });
    packCache.set(packName, pack);
  }
  return pack;
}

function normalizeOpenRing(rawRing) {
  if (!Array.isArray(rawRing) || rawRing.length < 3) return null;
  const cleaned = [];
  for (const pt of rawRing) {
    const x = Number(pt.x);
    const y = Number(pt.y);
    if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
    const prev = cleaned[cleaned.length - 1];
    if (!prev || Math.hypot(x - prev.x, y - prev.y) > 1e-5) {
      cleaned.push({ x, y });
    }
  }
  if (cleaned.length > 2) {
    const first = cleaned[0];
    const last = cleaned[cleaned.length - 1];
    if (Math.hypot(first.x - last.x, first.y - last.y) <= 1e-4) {
      cleaned.pop();
    }
  }
  return cleaned.length >= 3 ? cleaned : null;
}

function closeCoords(ring) {
  if (!Array.isArray(ring) || ring.length < 3) return null;
  const pts = ring.map((p) => [Number(p.x), Number(p.y)]);
  const first = pts[0];
  const last = pts[pts.length - 1];
  if (Math.hypot(first[0] - last[0], first[1] - last[1]) > 1e-7) {
    pts.push([first[0], first[1]]);
  }
  return pts.length >= 4 ? [pts] : null;
}

function overlapsExisting(ring, existingPolys) {
  if (!existingPolys.length) return false;
  const candidate = closeCoords(ring);
  if (!candidate) return true;
  for (const obs of existingPolys) {
    try {
      const hit = polygonClipping.intersection(candidate, obs);
      if (Array.isArray(hit) && hit.length > 0) return true;
    } catch {
      // Ignore degenerate obstacle geometry
    }
  }
  return false;
}

// ── Exact 2D Euclidean Clearance & Oriented Bounding Box Helpers ─────────────

function pointInOpenRing(pt, ring) {
  let inside = false;
  const n = ring.length;
  for (let i = 0, j = n - 1; i < n; j = i, i += 1) {
    const a = ring[i];
    const b = ring[j];
    const crosses = (a.y > pt.y) !== (b.y > pt.y)
      && pt.x < ((b.x - a.x) * (pt.y - a.y)) / ((b.y - a.y) || 1e-12) + a.x;
    if (crosses) inside = !inside;
  }
  return inside;
}

function pointSegDistSq(px, py, ax, ay, bx, by) {
  const dx = bx - ax;
  const dy = by - ay;
  const lenSq = dx * dx + dy * dy;
  if (lenSq < 1e-12) {
    const ex = px - ax;
    const ey = py - ay;
    return ex * ex + ey * ey;
  }
  let t = ((px - ax) * dx + (py - ay) * dy) / lenSq;
  if (t < 0) t = 0;
  else if (t > 1) t = 1;
  const ex = ax + t * dx - px;
  const ey = ay + t * dy - py;
  return ex * ex + ey * ey;
}

function orient2d(ax, ay, bx, by, cx, cy) {
  return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
}

function onSeg(ax, ay, bx, by, px, py) {
  return px >= Math.min(ax, bx) - 1e-9
    && px <= Math.max(ax, bx) + 1e-9
    && py >= Math.min(ay, by) - 1e-9
    && py <= Math.max(ay, by) + 1e-9;
}

function segmentsCrossOrTouch(a1, a2, b1, b2) {
  const o1 = orient2d(a1.x, a1.y, a2.x, a2.y, b1.x, b1.y);
  const o2 = orient2d(a1.x, a1.y, a2.x, a2.y, b2.x, b2.y);
  const o3 = orient2d(b1.x, b1.y, b2.x, b2.y, a1.x, a1.y);
  const o4 = orient2d(b1.x, b1.y, b2.x, b2.y, a2.x, a2.y);

  if (((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0)) && ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0))) {
    return true;
  }
  if (Math.abs(o1) <= 1e-9 && onSeg(a1.x, a1.y, a2.x, a2.y, b1.x, b1.y)) return true;
  if (Math.abs(o2) <= 1e-9 && onSeg(a1.x, a1.y, a2.x, a2.y, b2.x, b2.y)) return true;
  if (Math.abs(o3) <= 1e-9 && onSeg(b1.x, b1.y, b2.x, b2.y, a1.x, a1.y)) return true;
  if (Math.abs(o4) <= 1e-9 && onSeg(b1.x, b1.y, b2.x, b2.y, a2.x, a2.y)) return true;
  return false;
}

function segSegDistSq(a1, a2, b1, b2) {
  if (segmentsCrossOrTouch(a1, a2, b1, b2)) return 0;
  return Math.min(
    pointSegDistSq(a1.x, a1.y, b1.x, b1.y, b2.x, b2.y),
    pointSegDistSq(a2.x, a2.y, b1.x, b1.y, b2.x, b2.y),
    pointSegDistSq(b1.x, b1.y, a1.x, a1.y, a2.x, a2.y),
    pointSegDistSq(b2.x, b2.y, a1.x, a1.y, a2.x, a2.y),
  );
}

function ringContainedWithMargin(innerRing, outerRing, marginM) {
  if (!pointInOpenRing(innerRing[0], outerRing)) return false;
  const minSq = marginM * marginM;
  const ni = innerRing.length;
  const no = outerRing.length;
  for (let i = 0; i < ni; i += 1) {
    const a1 = innerRing[i];
    const a2 = innerRing[(i + 1) % ni];
    for (let j = 0; j < no; j += 1) {
      const b1 = outerRing[j];
      const b2 = outerRing[(j + 1) % no];
      if (segSegDistSq(a1, a2, b1, b2) < minSq) return false;
    }
  }
  return true;
}

function ringsDisjointWithGap(ringA, boxA, ringB, boxB, minGapM) {
  if (
    boxA.maxX + minGapM < boxB.minX ||
    boxB.maxX + minGapM < boxA.minX ||
    boxA.maxY + minGapM < boxB.minY ||
    boxB.maxY + minGapM < boxA.minY
  ) {
    return true;
  }
  if (pointInOpenRing(ringA[0], ringB) || pointInOpenRing(ringB[0], ringA)) {
    return false;
  }
  const minSq = minGapM * minGapM;
  const na = ringA.length;
  const nb = ringB.length;
  for (let i = 0; i < na; i += 1) {
    const a1 = ringA[i];
    const a2 = ringA[(i + 1) % na];
    for (let j = 0; j < nb; j += 1) {
      const b1 = ringB[j];
      const b2 = ringB[(j + 1) % nb];
      if (segSegDistSq(a1, a2, b1, b2) < minSq) return false;
    }
  }
  return true;
}

function ringClearOfRoads(ring, box, roads, extraClearanceM) {
  const n = ring.length;
  for (const road of roads) {
    const pts = road.points;
    const reqDist = Math.max(0.6, road.widthM * 0.5 + extraClearanceM);
    const reqSq = reqDist * reqDist;
    for (let r = 0; r < pts.length - 1; r += 1) {
      const p1 = pts[r];
      const p2 = pts[r + 1];
      if (
        Math.max(p1.x, p2.x) + reqDist < box.minX ||
        Math.min(p1.x, p2.x) - reqDist > box.maxX ||
        Math.max(p1.y, p2.y) + reqDist < box.minY ||
        Math.min(p1.y, p2.y) - reqDist > box.maxY
      ) {
        continue;
      }
      if (pointInOpenRing(p1, ring) || pointInOpenRing(p2, ring)) return false;
      for (let i = 0; i < n; i += 1) {
        if (segSegDistSq(ring[i], ring[(i + 1) % n], p1, p2) < reqSq) {
          return false;
        }
      }
    }
  }
  return true;
}

function computePrincipalFrame(ring) {
  let bestArea = Infinity;
  let bestUx = 1;
  let bestUy = 0;
  let bestBox = null;
  const n = ring.length;
  const maxEdges = Math.min(n, 16);

  for (let i = 0; i < maxEdges; i += 1) {
    const a = ring[i];
    const b = ring[(i + 1) % n];
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const len = Math.hypot(dx, dy);
    if (len < 1e-4) continue;
    const ux = dx / len;
    const uy = dy / len;
    let minU = Infinity;
    let maxU = -Infinity;
    let minV = Infinity;
    let maxV = -Infinity;
    for (const p of ring) {
      const u = p.x * ux + p.y * uy;
      const v = -p.x * uy + p.y * ux;
      if (u < minU) minU = u;
      if (u > maxU) maxU = u;
      if (v < minV) minV = v;
      if (v > maxV) maxV = v;
    }
    const area = (maxU - minU) * (maxV - minV);
    if (area < bestArea) {
      bestArea = area;
      bestUx = ux;
      bestUy = uy;
      bestBox = { minU, maxU, minV, maxV };
    }
  }

  if (!bestBox) {
    const b = bounds(ring);
    bestBox = { minU: b.minX, maxU: b.maxX, minV: b.minY, maxV: b.maxY };
  }
  return { ux: bestUx, uy: bestUy, ...bestBox };
}

function rebuildRingFromLocalBox(localCoords, ux, uy, minU, maxU, minV, maxV) {
  const spanU = maxU - minU;
  const spanV = maxV - minV;
  return localCoords.map(({ tu, tv }) => {
    const u = minU + tu * spanU;
    const v = minV + tv * spanV;
    return {
      x: u * ux - v * uy,
      y: u * uy + v * ux,
    };
  });
}

/**
 * Synchronized 4-facade directional "握手楼 / 一线天" footprint expansion for Cantonese urban villages.
 * Independently advances each building's 4 principal facades (+U, -U, +V, -V) in small synchronized steps
 * so front/rear yards and side gaps fill out into authentic ~0.75m–0.9m cold alleys while preserving
 * 100% of rectilinear 90° corners and preventing any overlap or road/parcel encroachment.
 */
function expandHandshakeFootprints(rings, targetRing, roads, existingOpenRings, maxExpandRatio, roadClearance) {
  if (!(maxExpandRatio > 0.005) || rings.length === 0) return rings;

  const minAlleyGapM = 0.75;
  const boundaryMarginM = 0.25;
  const roadMarginM = Math.max(0.50, Math.min(roadClearance, 0.95));
  const rounds = 5;

  const states = rings.map((r) => {
    const area = polygonArea(r);
    const frame = computePrincipalFrame(r);
    const spanU = Math.max(0.5, frame.maxU - frame.minU);
    const spanV = Math.max(0.5, frame.maxV - frame.minV);
    const localCoords = r.map((p) => ({
      tu: (p.x * frame.ux + p.y * frame.uy - frame.minU) / spanU,
      tv: (-p.x * frame.uy + p.y * frame.ux - frame.minV) / spanV,
    }));
    // Small/medium village lots expand generously on each facade; large slabs expand modestly
    const capFactor = area <= 240 ? 1.0 : area <= 480 ? 0.55 : 0.15;
    // Allow total span growth up to (1 + 2 * maxExpandRatio) across opposite facades
    const stepU = (spanU * maxExpandRatio * capFactor * 1.35) / rounds;
    const stepV = (spanV * maxExpandRatio * capFactor * 1.35) / rounds;
    return {
      current: r,
      box: bounds(r),
      ux: frame.ux,
      uy: frame.uy,
      minU: frame.minU,
      maxU: frame.maxU,
      minV: frame.minV,
      maxV: frame.maxV,
      localCoords,
      stepU,
      stepV,
    };
  });

  const existingStates = existingOpenRings.map((r) => ({
    ring: r,
    box: bounds(r),
  }));

  function canAccept(idx, candRing, candBox) {
    if (!ringContainedWithMargin(candRing, targetRing, boundaryMarginM)) return false;
    if (!ringClearOfRoads(candRing, candBox, roads, roadMarginM)) return false;
    for (const obs of existingStates) {
      if (!ringsDisjointWithGap(candRing, candBox, obs.ring, obs.box, minAlleyGapM)) return false;
    }
    for (let j = 0; j < states.length; j += 1) {
      if (idx === j) continue;
      const other = states[j];
      if (!ringsDisjointWithGap(candRing, candBox, other.current, other.box, minAlleyGapM)) return false;
    }
    return true;
  }

  // Facade directions: 0 = -U, 1 = +U, 2 = -V, 3 = +V
  for (let round = 0; round < rounds; round += 1) {
    for (let i = 0; i < states.length; i += 1) {
      const st = states[i];
      if (st.stepU <= 0.01 && st.stepV <= 0.01) continue;

      for (let dir = 0; dir < 4; dir += 1) {
        const nextMinU = dir === 0 ? st.minU - st.stepU : st.minU;
        const nextMaxU = dir === 1 ? st.maxU + st.stepU : st.maxU;
        const nextMinV = dir === 2 ? st.minV - st.stepV : st.minV;
        const nextMaxV = dir === 3 ? st.maxV + st.stepV : st.maxV;

        const candRing = rebuildRingFromLocalBox(
          st.localCoords,
          st.ux,
          st.uy,
          nextMinU,
          nextMaxU,
          nextMinV,
          nextMaxV,
        );
        const candBox = bounds(candRing);
        if (canAccept(i, candRing, candBox)) {
          st.minU = nextMinU;
          st.maxU = nextMaxU;
          st.minV = nextMinV;
          st.maxV = nextMaxV;
          st.current = candRing;
          st.box = candBox;
        }
      }
    }
  }

  return states.map((s) => s.current);
}

// ── Architectural Footprint Metrics & Realistic Skyline Inference ────────────

function computeFootprintMetrics(ring, parcelRing) {
  const area = polygonArea(ring);
  const centroid = polygonCentroid(ring);

  // Oriented bounding box along polygon edges for accurate slab aspect ratio
  let bestArea = Infinity;
  let longSide = Math.sqrt(Math.max(1, area));
  let shortSide = longSide;
  const n = ring.length;
  const maxEdgesToSample = Math.min(n, 16);
  for (let i = 0; i < maxEdgesToSample; i += 1) {
    const a = ring[i];
    const b = ring[(i + 1) % n];
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const len = Math.hypot(dx, dy);
    if (len < 1e-4) continue;
    const ux = dx / len;
    const uy = dy / len;
    let minU = Infinity;
    let maxU = -Infinity;
    let minV = Infinity;
    let maxV = -Infinity;
    for (const p of ring) {
      const u = p.x * ux + p.y * uy;
      const v = -p.x * uy + p.y * ux;
      if (u < minU) minU = u;
      if (u > maxU) maxU = u;
      if (v < minV) minV = v;
      if (v > maxV) maxV = v;
    }
    const spanU = maxU - minU;
    const spanV = maxV - minV;
    const obbArea = spanU * spanV;
    if (obbArea < bestArea) {
      bestArea = obbArea;
      longSide = Math.max(spanU, spanV);
      shortSide = Math.max(0.5, Math.min(spanU, spanV));
    }
  }

  let distSq = Infinity;
  const np = parcelRing.length;
  for (let i = 0; i < np; i += 1) {
    const p1 = parcelRing[i];
    const p2 = parcelRing[(i + 1) % np];
    const dSq = pointSegDistSq(centroid.x, centroid.y, p1.x, p1.y, p2.x, p2.y);
    if (dSq < distSq) distSq = dSq;
  }

  return {
    area,
    longSide,
    shortSide,
    aspect: longSide / shortSide,
    distToPerimeter: Math.sqrt(distSq),
  };
}

function pickFrom(arr, rng) {
  return arr[Math.min(arr.length - 1, Math.floor(rng() * arr.length))];
}

function randInt(min, max, rng) {
  if (max <= min) return min;
  return min + Math.floor(rng() * (max - min + 1));
}

function parsePositiveInt(val) {
  if (val === undefined || val === null) return null;
  const n = Number.parseInt(String(val).trim(), 10);
  return Number.isFinite(n) && n >= 1 && n <= 200 ? n : null;
}

function parsePositiveFloat(val) {
  if (val === undefined || val === null) return null;
  const cleaned = String(val).replace(/m$/i, '').trim();
  const n = Number.parseFloat(cleaned);
  return Number.isFinite(n) && n >= 2.0 && n <= 800.0 ? n : null;
}

function formatHeight(meters) {
  const rounded = Math.round(meters * 10) / 10;
  return Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1);
}

function inferStyleHeight(style, metrics, parcelProfile, rng) {
  const { area, shortSide, aspect, distToPerimeter } = metrics;

  switch (style) {
    case 'china-urban-village': {
      // Cantonese urban village ("城中村握手楼"):
      // ~10% 2–3F old grey-brick house / ancestral hall,
      // ~75% 5–8F classic self-built tenement (weighted 6–7F),
      // ~15% 8–11F perimeter/corner rental apartment with ground-floor shop.
      if (area < 30) {
        const lv = rng() < 0.65 ? 1 : 2;
        return { levels: lv, heightM: lv * 3.0 };
      }
      const r = rng();
      if ((area < 72 && r < 0.20) || (distToPerimeter > 18 && r < 0.10)) {
        const lv = r < 0.04 ? 2 : 3;
        return { levels: lv, heightM: lv * 3.2 + 0.3 };
      }
      if ((distToPerimeter < 16 || area > 125) && r > 0.72) {
        const lv = pickFrom([8, 9, 9, 10, 10, 11], rng);
        return { levels: lv, heightM: lv * 3.1 + 0.8 };
      }
      const lv = pickFrom([5, 6, 6, 6, 7, 7, 7, 8, 8], rng);
      return { levels: lv, heightM: lv * 3.1 + 0.5 };
    }

    case 'china-old-town': {
      // Historic Chinese old-town alleys & shophouses (1–3F traditional brick/timber scale, perimeter 2–4F骑楼)
      if (area < 55) {
        const lv = rng() < 0.65 ? 1 : 2;
        return { levels: lv, heightM: lv * 3.0 + 0.6 };
      }
      if (distToPerimeter < 15 && area > 95) {
        const lv = pickFrom([2, 2, 3, 3, 4], rng);
        return { levels: lv, heightM: lv * 3.3 + 0.6 };
      }
      const lv = pickFrom([1, 2, 2, 2, 3, 3], rng);
      return { levels: lv, heightM: lv * 3.1 + 0.6 };
    }

    case 'china': {
      if (area < 95) {
        const lv = pickFrom([1, 2, 2, 3], rng);
        return { levels: lv, heightM: lv * 3.1 };
      }
      if (area > 1150 && shortSide > 20) {
        const lv = pickFrom([3, 4, 4, 5], rng);
        return { levels: lv, heightM: lv * 4.2 + 0.6 };
      }
      // Point tower vs residential slab using Chinese code quanta (6F / 7F / 11F / 18F / 26F)
      if (area >= 220 && area <= 680 && aspect < 1.8 && shortSide >= 12) {
        const towerQuanta = parcelProfile === 'low'
          ? [9, 11, 11, 14]
          : parcelProfile === 'mid'
            ? [16, 18, 18, 21, 24]
            : [21, 24, 26, 28, 32];
        const lv = pickFrom(towerQuanta, rng);
        return { levels: lv, heightM: lv * 3.0 + 0.9 };
      }
      const slabQuanta = parcelProfile === 'low'
        ? [5, 6, 6, 6, 7]
        : parcelProfile === 'mid'
          ? [6, 7, 11, 11, 11, 18]
          : [11, 18, 18, 18, 24];
      const lv = pickFrom(slabQuanta, rng);
      return { levels: lv, heightM: lv * 3.0 + 0.6 };
    }

    case 'japan': {
      if (area < 145) {
        const r = rng();
        const lv = r < 0.06 ? 1 : r < 0.78 ? 2 : 3;
        return { levels: lv, heightM: lv * 2.9 + 0.4 };
      }
      if (area < 420) {
        const lv = pickFrom([3, 3, 4, 4, 5, 6], rng);
        return { levels: lv, heightM: lv * 3.0 + 0.5 };
      }
      const lv = pickFrom([6, 7, 8, 10, 12, 14], rng);
      return { levels: lv, heightM: lv * 3.05 + 0.6 };
    }

    case 'europe': {
      if (area < 90) {
        const lv = pickFrom([2, 2, 3], rng);
        return { levels: lv, heightM: lv * 3.2 + 0.4 };
      }
      const lv = pickFrom([4, 5, 5, 6, 6, 7], rng);
      return { levels: lv, heightM: lv * 3.35 + 0.6 };
    }

    case 'north-america': {
      if (area < 240) {
        const lv = rng() < 0.52 ? 1 : 2;
        return { levels: lv, heightM: lv * 3.05 + 0.5 };
      }
      if (area < 700) {
        const lv = pickFrom([2, 2, 3, 3, 4], rng);
        return { levels: lv, heightM: lv * 3.3 + 0.5 };
      }
      const lv = pickFrom([3, 4, 5, 6], rng);
      return { levels: lv, heightM: lv * 3.5 + 0.6 };
    }

    case 'global-mixed-residential': {
      if (area < 130) {
        const lv = pickFrom([2, 3, 3, 4], rng);
        return { levels: lv, heightM: lv * 3.0 + 0.4 };
      }
      if (area < 460) {
        const lv = pickFrom([5, 6, 6, 7, 8, 9], rng);
        return { levels: lv, heightM: lv * 3.05 + 0.5 };
      }
      const lv = pickFrom([8, 10, 11, 12, 15, 18], rng);
      return { levels: lv, heightM: lv * 3.05 + 0.7 };
    }

    case 'global-commercial': {
      if (area < 160) {
        const lv = pickFrom([2, 2, 3, 4], rng);
        return { levels: lv, heightM: lv * 3.9 + 0.5 };
      }
      if (area > 900 && shortSide > 20) {
        const lv = pickFrom([3, 4, 4, 5, 6], rng);
        return { levels: lv, heightM: lv * 4.8 + 0.8 };
      }
      const lv = pickFrom([3, 4, 4, 5, 6], rng);
      return { levels: lv, heightM: lv * 4.2 + 0.6 };
    }

    case 'global-office': {
      if (area < 180) {
        const lv = pickFrom([3, 4, 5, 6], rng);
        return { levels: lv, heightM: lv * 4.0 + 0.6 };
      }
      if (area > 1650 && shortSide > 28) {
        const lv = pickFrom([4, 5, 6, 7, 8], rng);
        return { levels: lv, heightM: lv * 4.5 + 0.8 };
      }
      const tier = rng();
      const lv = tier < 0.35
        ? pickFrom([8, 10, 12, 15], rng)
        : tier < 0.82
          ? pickFrom([18, 22, 26, 30, 34], rng)
          : pickFrom([38, 42, 46], rng);
      return { levels: lv, heightM: lv * 4.2 + 1.2 };
    }

    case 'global-industrial': {
      if (area < 120) {
        const lv = rng() < 0.7 ? 1 : 2;
        return { levels: lv, heightM: lv * 3.8 + 0.4 };
      }
      if (area < 520) {
        const lv = pickFrom([2, 2, 3, 4], rng);
        return { levels: lv, heightM: lv * 4.5 + 0.6 };
      }
      if (rng() < 0.65) {
        const bayH = pickFrom([7.5, 8.0, 8.5, 9.0, 9.5], rng);
        return { levels: 1, heightM: bayH };
      }
      return { levels: 2, heightM: 12.0 };
    }

    default: {
      const lv = randInt(4, 7, rng);
      return { levels: lv, heightM: lv * 3.0 + 0.5 };
    }
  }
}

function buildFinalTags(rawTags, style, overrideBuildingTag, heightCfg, metrics, parcelProfile, rng) {
  const out = {};
  if (rawTags && typeof rawTags === 'object') {
    for (const [k, v] of Object.entries(rawTags)) {
      if (ALLOWED_TAG_KEYS.has(k) && v !== undefined && v !== null && String(v).trim() !== '') {
        out[k] = String(v).trim();
      }
    }
  }

  const isUrbanVillage = style === 'china-urban-village';
  const isOldTown = style === 'china-old-town';
  if (isUrbanVillage) {
    // Cantonese urban villages have flat concrete rooftops (天台晒台), never Japanese pitched roofs
    out['roof:shape'] = 'flat';
    delete out['roof:levels'];
  } else if (isOldTown) {
    out['roof:shape'] = rng() < 0.72 ? 'gabled' : 'flat';
    delete out['roof:levels'];
  }

  let levels = parsePositiveInt(out['building:levels']);
  let heightM = parsePositiveFloat(out.height);
  const stdFloorH = STANDARD_FLOOR_HEIGHT_BY_STYLE[style] || 3.0;

  if (heightCfg.mode === 'custom') {
    const minL = heightCfg.minLevels;
    const maxL = heightCfg.maxLevels;
    if (maxL <= minL) {
      levels = minL;
    } else if (metrics.area < 45) {
      levels = randInt(minL, Math.max(minL, Math.min(maxL, minL + 2)), rng);
    } else {
      levels = randInt(minL, maxL, rng);
    }
    heightM = levels * heightCfg.floorHeightM;
  } else if (isUrbanVillage || isOldTown || (levels === null && heightM === null)) {
    const inferred = inferStyleHeight(style, metrics, parcelProfile, rng);
    levels = inferred.levels;
    heightM = inferred.heightM;
  } else if (levels !== null && heightM === null) {
    heightM = levels * stdFloorH + 0.5;
  } else if (levels === null && heightM !== null) {
    levels = Math.max(1, Math.round(heightM / stdFloorH));
  }

  out['building:levels'] = String(levels);
  out.height = formatHeight(heightM);

  if (overrideBuildingTag && overrideBuildingTag !== 'auto') {
    out.building = overrideBuildingTag;
  } else if (isUrbanVillage) {
    out.building = levels >= 4 ? 'apartments' : 'residential';
  } else if (
    !out.building ||
    out.building === 'yes' ||
    out.building === 'construction' ||
    out.building === 'train_station'
  ) {
    out.building = DEFAULT_BUILDING_BY_STYLE[style] || 'yes';
  }

  return out;
}

function prepareTargetRing(rawRing, setback) {
  if (!Array.isArray(rawRing) || rawRing.length < 3) {
    throw new Error('地块顶点不足 3 个');
  }
  const base = rawRing.map((p) => ({ x: Number(p.x), y: Number(p.y) }));
  const inset = Number(setback);
  if (!(inset > 0.05)) return base;
  try {
    const res = insetRing(base, [], inset);
    if (
      res &&
      Array.isArray(res.ring) &&
      res.ring.length >= 4 &&
      !selfIntersects(res.ring) &&
      polygonArea(res.ring) > 60
    ) {
      return res.ring;
    }
  } catch {
    // Fallback to original ring when parcel has acute/narrow corners under large setback
  }
  return base;
}

async function handleGenerate(req) {
  const defaultStyle = VALID_STYLES.has(req.style) ? req.style : 'china';
  const seed = req.seed ?? 42;
  const setback = Number.isFinite(Number(req.setback)) ? Math.max(0, Number(req.setback)) : 0;
  const roadClearance = Number.isFinite(Number(req.roadClearance)) ? Math.max(0, Number(req.roadClearance)) : 1.5;
  const allowSplit = req.allowSplit !== false;
  const overrideBuildingTag = req.buildingTag || 'auto';

  const rawMinLv = Number.isFinite(Number(req.minLevels)) ? Math.round(Number(req.minLevels)) : 5;
  const rawMaxLv = Number.isFinite(Number(req.maxLevels)) ? Math.round(Number(req.maxLevels)) : 8;
  const minLevels = Math.max(1, Math.min(80, Math.min(rawMinLv, rawMaxLv)));
  const maxLevels = Math.max(minLevels, Math.min(80, Math.max(rawMinLv, rawMaxLv)));
  const floorHeightM = Number.isFinite(Number(req.floorHeightM))
    ? Math.max(2.4, Math.min(12.0, Number(req.floorHeightM)))
    : 3.1;
  const heightCfg = {
    mode: req.heightMode === 'custom' ? 'custom' : 'auto',
    minLevels,
    maxLevels,
    floorHeightM,
  };

  const handshakeExpand = Number.isFinite(Number(req.handshakeExpand))
    ? Math.max(0, Math.min(0.40, Number(req.handshakeExpand)))
    : 0.22;

  const parcels = Array.isArray(req.parcels) ? req.parcels : [];

  const allBuildings = [];
  const usedStyles = new Set();
  let skippedParcels = 0;

  for (let i = 0; i < parcels.length; i += 1) {
    const parcel = parcels[i];
    const style = VALID_STYLES.has(parcel.style) ? parcel.style : defaultStyle;
    usedStyles.add(style);
    const packName = resolveBasePackName(style);
    const pack = await getPack(style);

    const parcelOpenRing = normalizeOpenRing(parcel.ring);
    if (!parcelOpenRing) {
      skippedParcels += 1;
      continue;
    }

    const effectiveSetback = style === 'china-urban-village' ? Math.min(setback, 1.0) : setback;
    const targetRingRaw = prepareTargetRing(parcel.ring, effectiveSetback);
    const targetOpenRing = normalizeOpenRing(targetRingRaw);
    if (!targetOpenRing || polygonArea(targetOpenRing) < 50) {
      skippedParcels += 1;
      continue;
    }

    const roads = Array.isArray(parcel.roads)
      ? parcel.roads
          .filter((r) => Array.isArray(r.points) && r.points.length >= 2)
          .map((r) => ({
            points: r.points.map((p) => ({ x: Number(p.x), y: Number(p.y) })),
            widthM: Number.isFinite(Number(r.widthM)) ? Number(r.widthM) : 4,
            deadEnd: Boolean(r.deadEnd),
          }))
      : [];

    const existingOpenRings = Array.isArray(parcel.existingBuildings)
      ? parcel.existingBuildings.map(normalizeOpenRing).filter(Boolean)
      : [];
    const existingPolys = existingOpenRings.map(closeCoords).filter(Boolean);

    try {
      const effectiveRoadClearance = style === 'china-urban-village'
        ? Math.min(roadClearance, 1.0)
        : roadClearance;

      const placed = placeTemplate(pack, targetRingRaw, {
        roads,
        roadClearance: effectiveRoadClearance,
        random: createSeededRandom(`${seed}::parcel-${i}::${packName}`),
        allowSplit,
        qualityFirst: true,
      });

      const acceptedRings = [];
      const acceptedSrc = [];
      for (let bIdx = 0; bIdx < (placed.buildings?.length ?? 0); bIdx += 1) {
        const bRing = placed.buildings[bIdx];
        const openRing = normalizeOpenRing(bRing);
        if (!openRing) continue;
        if (overlapsExisting(openRing, existingPolys)) continue;
        acceptedRings.push(openRing);
        acceptedSrc.push(placed.template?.buildings?.[bIdx]);
      }

      const finalRings = style === 'china-urban-village' && handshakeExpand > 0.005
        ? expandHandshakeFootprints(
            acceptedRings,
            targetOpenRing,
            roads,
            existingOpenRings,
            handshakeExpand,
            effectiveRoadClearance,
          )
        : acceptedRings;

      const parcelRng = createSeededRandom(`${seed}::skyline-${i}::${style}`);
      const profileRoll = parcelRng();
      const parcelProfile = profileRoll < 0.30 ? 'low' : profileRoll < 0.72 ? 'mid' : 'high';

      for (let k = 0; k < finalRings.length; k += 1) {
        const roundedRing = finalRings[k].map((pt) => ({
          x: Number(pt.x.toFixed(4)),
          y: Number(pt.y.toFixed(4)),
        }));
        if (roundedRing.length < 3) continue;

        const bldRng = createSeededRandom(`${seed}::p-${i}::b-${k}::${style}`);
        const metrics = computeFootprintMetrics(roundedRing, parcelOpenRing);
        const tags = buildFinalTags(
          acceptedSrc[k]?.tags,
          style,
          overrideBuildingTag,
          heightCfg,
          metrics,
          parcelProfile,
          bldRng,
        );

        allBuildings.push({
          ring: roundedRing,
          tags,
          style,
        });
      }
    } catch (err) {
      skippedParcels += 1;
      process.stderr.write(`[ofmp-bridge] parcel ${i} skipped: ${err?.message || err}\n`);
    }
  }

  return {
    ok: true,
    buildings: allBuildings,
    styles: [...usedStyles],
    skippedParcels,
  };
}

const rl = readline.createInterface({
  input: process.stdin,
  crlfDelay: Infinity,
});

let queue = Promise.resolve();
let stdinClosed = false;

rl.on('line', (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  queue = queue.then(async () => {
    let reqId = null;
    try {
      const req = JSON.parse(trimmed);
      reqId = req.id ?? null;
      if (req.cmd === 'ping') {
        process.stdout.write(`${JSON.stringify({ id: reqId, ok: true, pong: true })}\n`);
        return;
      }
      const res = await handleGenerate(req);
      process.stdout.write(`${JSON.stringify({ id: reqId, ...res })}\n`);
    } catch (err) {
      process.stdout.write(
        `${JSON.stringify({ id: reqId, ok: false, error: err?.message || String(err) })}\n`,
      );
    }
  });
});

rl.on('close', () => {
  stdinClosed = true;
  queue.finally(() => {
    if (stdinClosed) process.exit(0);
  });
});
