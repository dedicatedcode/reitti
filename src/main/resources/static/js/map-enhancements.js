/**
 * High-detail regional map enhancements (orthoimagery & 3D city models).
 *
 * Loads the catalog once per page session from the Reitti backend (which merges the bundled
 * fallback with https://static.reitti.dev/map-enhancements.json using ETag caching) and answers
 * spatial queries for MapRenderer and SatelliteBuildingsLayer.
 *
 * Regional datasets apply automatically whenever the viewport intersects a covered region.
 * The feature can be disabled completely server-side via reitti.map.enhancements.enabled=false.
 */
class MapEnhancementsManager {
    static get CATALOG_URL() {
        const contextPath = (window.contextPath || '').replace(/\/$/, '');
        return `${window.location.origin}${contextPath}/api/v1/tiles/enhancements/catalog.json`;
    }

    constructor() {
        this.catalog = null;
        this.catalogPromise = null;
        this.enabled = true;
        this.datasetsById = new Map();
        this.coveragePolygons = new Map(); // datasetId -> array of polygon coordinate arrays
    }

    isEnabled() {
        return this.enabled && window.reittiMapEnhancementsEnabled !== false;
    }

    hasLoaded() {
        return this.catalog !== null;
    }

    /**
     * Loads the catalog once per page session. Resolves to true when enabled and ready.
     */
    async ensureLoaded() {
        if (!this.isEnabled()) return false;
        if (this.catalog) return this.enabled;
        if (!this.catalogPromise) {
            this.catalogPromise = this._fetchCatalog()
                .then(catalog => {
                    this.catalog = catalog || { enabled: false, datasets: [] };
                    this.enabled = this.catalog.enabled !== false;
                    this._index();
                    return this.enabled;
                })
                .catch(err => {
                    console.warn('MapEnhancementsManager: failed to load catalog', err);
                    this.catalogPromise = null;
                    return false;
                });
        }
        return this.catalogPromise;
    }

    async _fetchCatalog() {
        const resp = await fetch(MapEnhancementsManager.CATALOG_URL, {
            credentials: 'same-origin'
        });
        if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
        return resp.json();
    }

    _index() {
        this.datasetsById.clear();
        this.coveragePolygons.clear();
        if (!this.enabled) return;
        for (const ds of this.catalog?.datasets || []) {
            this.datasetsById.set(ds.id, ds);
            if (ds.coverage && Array.isArray(ds.coverage.coordinates)) {
                const polys = ds.coverage.type === 'MultiPolygon'
                    ? ds.coverage.coordinates
                    : [ds.coverage.coordinates];
                this.coveragePolygons.set(ds.id, polys);
            }
        }
    }

    getDataset(id) {
        return this.datasetsById.get(id) || null;
    }

    /**
     * Imagery datasets whose bbox intersects [west, south, east, north] at the given zoom,
     * ordered by ascending priority so higher-priority layers stack on top in MapLibre.
     * Note: intentionally does NOT cap at ds.maxZoom so MapLibre keeps the layer mounted and
     * smoothly overzooms native maxzoom tiles when the user zooms deeper (e.g. z > 20 in Berlin).
     */
    getImageryForBounds(bounds, zoom) {
        if (!this.enabled || !this.catalog) return [];
        const [west, south, east, north] = bounds;
        return (this.catalog.datasets || [])
            .filter(ds => ds.kind === 'imagery')
            .filter(ds => zoom >= (ds.minZoom ?? 0))
            .filter(ds => this._coverageIntersectsBounds(ds, west, south, east, north))
            .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0));
    }

    /**
     * Imagery candidates covering tile (z, x, y), ordered by DESCENDING priority so the highest
     * quality regional source is tried first (before falling back to global satellite).
     */
    getImageryForTile(z, x, y) {
        const bounds = this._tileBounds(z, x, y);
        const midLng = (bounds[0] + bounds[2]) * 0.5;
        const midLat = (bounds[1] + bounds[3]) * 0.5;
        return this.getImageryForBounds(bounds, z)
            .filter(ds => z <= (ds.maxZoom ?? 22))
            .filter(ds => this.isInsideCoverage(ds, midLng, midLat))
            .reverse();
    }

    /**
     * Active buildings_3d datasets covering the viewport in the given mode ('map' | 'satellite'),
     * ordered by descending priority.
     */
    getBuildings3dForBounds(bounds, zoom, mode) {
        if (!this.enabled || !this.catalog) return [];
        const [west, south, east, north] = bounds;
        return (this.catalog.datasets || [])
            .filter(ds => ds.kind === 'buildings_3d')
            .filter(ds => !ds.modes || ds.modes.length === 0 || ds.modes.includes(mode))
            .filter(ds => zoom >= (ds.minZoom ?? 0))
            .filter(ds => this._coverageIntersectsBounds(ds, west, south, east, north))
            .sort((a, b) => (b.priority ?? 0) - (a.priority ?? 0));
    }

    _coverageIntersectsBounds(dataset, west, south, east, north) {
        if (!this._bboxIntersects(dataset.bbox, west, south, east, north)) {
            return false;
        }
        const polys = this.coveragePolygons.get(dataset.id);
        if (!polys || polys.length === 0) {
            return true;
        }
        // 1) Viewport center or corners inside polygon
        const midLng = (west + east) * 0.5;
        const midLat = (south + north) * 0.5;
        if (this.isInsideCoverage(dataset, midLng, midLat)
            || this.isInsideCoverage(dataset, west, south)
            || this.isInsideCoverage(dataset, east, south)
            || this.isInsideCoverage(dataset, east, north)
            || this.isInsideCoverage(dataset, west, north)) {
            return true;
        }
        // 2) Any polygon vertex inside viewport or edge intersecting viewport
        for (const poly of polys) {
            const ring = poly?.[0];
            if (!ring || ring.length < 4) continue;
            for (let i = 0; i < ring.length - 1; i++) {
                const [ax, ay] = ring[i];
                const [bx, by] = ring[i + 1];
                if (ax >= west && ax <= east && ay >= south && ay <= north) {
                    return true;
                }
                if (MapEnhancementsManager._segmentIntersectsRect(ax, ay, bx, by, west, south, east, north)) {
                    return true;
                }
            }
        }
        return false;
    }

    static _segmentIntersectsRect(x1, y1, x2, y2, west, south, east, north) {
        // Liang-Barsky clipping test
        const dx = x2 - x1;
        const dy = y2 - y1;
        let t0 = 0;
        let t1 = 1;
        const checks = [
            [-dx, x1 - west],
            [dx, east - x1],
            [-dy, y1 - south],
            [dy, north - y1]
        ];
        for (const [p, q] of checks) {
            if (p === 0) {
                if (q < 0) return false;
            } else {
                const t = q / p;
                if (p < 0) {
                    if (t > t1) return false;
                    if (t > t0) t0 = t;
                } else {
                    if (t < t0) return false;
                    if (t < t1) t1 = t;
                }
            }
        }
        return t0 <= t1;
    }

    /**
     * Returns true when [lng, lat] falls inside the dataset's coverage polygon (or bbox fallback).
     */
    isInsideCoverage(dataset, lng, lat) {
        if (!dataset) return false;
        const b = dataset.bbox;
        if (!b || lng < b[0] || lng > b[2] || lat < b[1] || lat > b[3]) {
            return false;
        }
        const polys = this.coveragePolygons.get(dataset.id);
        if (!polys || polys.length === 0) {
            return true;
        }
        for (const poly of polys) {
            if (!poly || !poly[0] || poly[0].length < 4) continue;
            if (!MapEnhancementsManager._pointInRing(lng, lat, poly[0])) continue;
            let inHole = false;
            for (let h = 1; h < poly.length; h++) {
                if (poly[h] && poly[h].length >= 4 && MapEnhancementsManager._pointInRing(lng, lat, poly[h])) {
                    inHole = true;
                    break;
                }
            }
            if (!inHole) return true;
        }
        return false;
    }

    /**
     * Returns a GeoJSON Feature representing the dataset's coverage area (coverage polygon or bbox)
     * for use with MapLibre's `within` filter expression.
     */
    getCoverageFeature(dataset) {
        if (!dataset) return null;
        if (dataset.coverage && (dataset.coverage.type === 'Polygon' || dataset.coverage.type === 'MultiPolygon')) {
            return { type: 'Feature', properties: {}, geometry: dataset.coverage };
        }
        const b = dataset.bbox;
        if (!b || b.length !== 4) return null;
        const [w, s, e, n] = b;
        return {
            type: 'Feature',
            properties: {},
            geometry: {
                type: 'Polygon',
                coordinates: [[[w, s], [e, s], [e, n], [w, n], [w, s]]]
            }
        };
    }

    _bboxIntersects(bbox, west, south, east, north) {
        if (!bbox || bbox.length !== 4) return false;
        return bbox[0] <= east && bbox[2] >= west && bbox[1] <= north && bbox[3] >= south;
    }

    _tileBounds(z, x, y) {
        const n = 2 ** z;
        const west = (x / n) * 360 - 180;
        const east = ((x + 1) / n) * 360 - 180;
        const north = MapEnhancementsManager._tileLat(y, z);
        const south = MapEnhancementsManager._tileLat(y + 1, z);
        return [west, south, east, north];
    }

    static _tileLat(y, z) {
        const n = 2 ** z;
        const rad = Math.atan(Math.sinh(Math.PI * (1 - (2 * y) / n)));
        return (rad * 180) / Math.PI;
    }

    static hasRasterColor(color) {
        if (!color || typeof color !== 'object') return false;
        return (Number.isFinite(color.saturation) && color.saturation !== 0)
            || (Number.isFinite(color.contrast) && color.contrast !== 0)
            || (Number.isFinite(color.brightnessMin) && color.brightnessMin !== 0)
            || (Number.isFinite(color.brightnessMax) && color.brightnessMax !== 1);
    }

    /**
     * Applies the exact MapLibre GL JS raster color pipeline (saturation -> contrast ->
     * brightness-min/max) to a 2D canvas in place so building rooftops match ground tiles.
     */
    static applyRasterColorToCanvas(canvas, ctx, color) {
        if (!canvas || !ctx || !MapEnhancementsManager.hasRasterColor(color)) return;
        const sat = Number.isFinite(color.saturation) ? color.saturation : 0;
        const con = Number.isFinite(color.contrast) ? color.contrast : 0;
        const bMin = Number.isFinite(color.brightnessMin) ? color.brightnessMin : 0;
        const bMax = Number.isFinite(color.brightnessMax) ? color.brightnessMax : 1;

        const satFactor = sat > 0 ? (1 - 1 / (1.001 - sat)) : -sat;
        const conFactor = con > 0 ? (1 / (1 - con)) : (1 + con);
        const bSpan = bMax - bMin;

        const img = ctx.getImageData(0, 0, canvas.width, canvas.height);
        const d = img.data;
        for (let i = 0; i < d.length; i += 4) {
            let r = d[i] / 255;
            let g = d[i + 1] / 255;
            let b = d[i + 2] / 255;

            if (sat !== 0) {
                const maxC = r > g ? (r > b ? r : b) : (g > b ? g : b);
                const minC = r < g ? (r < b ? r : b) : (g < b ? g : b);
                const avg = (maxC + minC) * 0.5;
                r += (avg - r) * satFactor;
                g += (avg - g) * satFactor;
                b += (avg - b) * satFactor;
            }
            if (con !== 0) {
                r = (r - 0.5) * conFactor + 0.5;
                g = (g - 0.5) * conFactor + 0.5;
                b = (b - 0.5) * conFactor + 0.5;
            }
            r = bMin + r * bSpan;
            g = bMin + g * bSpan;
            b = bMin + b * bSpan;

            d[i] = r <= 0 ? 0 : (r >= 1 ? 255 : Math.round(r * 255));
            d[i + 1] = g <= 0 ? 0 : (g >= 1 ? 255 : Math.round(g * 255));
            d[i + 2] = b <= 0 ? 0 : (b >= 1 ? 255 : Math.round(b * 255));
        }
        ctx.putImageData(img, 0, 0);
    }

    static _pointInRing(lng, lat, ring) {
        let inside = false;
        for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
            const xi = ring[i][0], yi = ring[i][1];
            const xj = ring[j][0], yj = ring[j][1];
            const intersect = ((yi > lat) !== (yj > lat))
                && (lng < ((xj - xi) * (lat - yi)) / (yj - yi) + xi);
            if (intersect) inside = !inside;
        }
        return inside;
    }
}

window.MapEnhancementsManager = MapEnhancementsManager;
window.reittiMapEnhancements = new MapEnhancementsManager();
