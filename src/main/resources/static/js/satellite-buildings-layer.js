/**
 * Custom MapLibre WebGL2 3D layer that extrudes vector building footprints and
 * projects the active satellite raster tiles directly onto building roofs,
 * with color-harmonized sunlit/shaded architectural walls and terrain alignment.
 */
class SatelliteBuildingsLayer {
    static get LAYER_ID() {
        return 'reitti-satellite-buildings-3d';
    }

    static get EXTENT() {
        return 8192;
    }

    static get SUBTILE_PX() {
        return 256;
    }

    static get VERTEX_SHADER() {
        return `#version 300 es
precision highp float;

uniform mat4 u_matrix;
uniform float u_height_scale;
uniform vec2 u_uv_offset;
uniform vec2 u_uv_scale;

layout(location = 0) in vec2 a_xy;
layout(location = 1) in vec2 a_z;      // (groundZ, relZ)
layout(location = 2) in vec3 a_normal; // outward normal in tile space (x east, y south, z up)
layout(location = 3) in vec2 a_uv_xy;  // chunk-normalized xy for satellite texture lookup
layout(location = 4) in vec3 a_meta;   // (vFrac 0..1, isRoof 0|1, heightAboveBaseMeters)

out vec3 v_normal;
out vec2 v_uv;
out vec3 v_meta;

void main() {
    float relZ = a_z.y < 0.0 ? a_z.y : a_z.y * u_height_scale;
    float z = a_z.x + relZ;
    gl_Position = u_matrix * vec4(a_xy, z, 1.0);
    v_normal = a_normal;
    v_uv = a_uv_xy * u_uv_scale + u_uv_offset;
    v_meta = vec3(a_meta.x, a_meta.y, a_meta.z * u_height_scale);
}
`;
    }

    static get FRAGMENT_SHADER() {
        return `#version 300 es
precision highp float;

uniform sampler2D u_sat;
uniform vec3 u_sun_dir;
uniform float u_opacity;
uniform float u_zoom;

in vec3 v_normal;
in vec2 v_uv;
in vec3 v_meta;

out vec4 fragColor;

void main() {
    vec2 uv = clamp(v_uv, vec2(0.001), vec2(0.999));
    vec4 sat = texture(u_sat, uv);
    bool hasSat = sat.a > 0.5;
    vec3 satRgb = hasSat ? clamp(sat.rgb / sat.a, 0.0, 1.0) : vec3(0.0);
    float isRoof = v_meta.y;

    vec3 col;
    if (isRoof > 0.5) {
        if (hasSat) {
            float luma = dot(satRgb, vec3(0.2126, 0.7152, 0.0722));
            // Gently soften harsh contrast and saturation so projected roofs integrate naturally with walls
            vec3 softSat = mix(vec3(luma), satRgb, 0.86);
            vec3 roofCol = mix(softSat, vec3(0.48, 0.48, 0.47), 0.14);
            col = clamp(roofCol * 1.02, 0.0, 1.0);
        } else {
            col = vec3(0.56, 0.57, 0.58);
        }
    } else {
        vec3 n = normalize(v_normal);
        vec3 neutralWall = vec3(0.67, 0.66, 0.63);
        vec3 wallBase = neutralWall;
        if (hasSat) {
            float luma = dot(satRgb, vec3(0.2126, 0.7152, 0.0722));
            // Uniform per-building wall tone harmonized to the centroid roof color
            vec3 roofTint = mix(vec3(luma), satRgb, 0.28);
            roofTint = clamp(roofTint * 1.08 + vec3(0.10), 0.38, 0.76);
            wallBase = mix(neutralWall, roofTint, 0.42);
        }

        // Hemisphere + directional daylight matched to aerial imagery exposure
        float ndl = dot(n, u_sun_dir);
        float sun = clamp(ndl, 0.0, 1.0);
        float hemi = 0.5 + 0.5 * ndl;
        vec3 shadowCol = vec3(0.52, 0.57, 0.66);
        vec3 sunCol = vec3(1.06, 1.03, 0.96);
        vec3 lighting = mix(shadowCol, sunCol, hemi * 0.55 + sun * 0.45);

        // Ground-contact AO at base + subtle under-eave shadow below roofline
        float baseAo = mix(0.56, 1.0, smoothstep(0.0, 0.72, v_meta.x));
        float eaveAo = mix(1.0, 0.80, smoothstep(0.86, 1.0, v_meta.x));

        // Ultra-subtle floor banding on taller walls, faded cleanly with distance to avoid aliasing
        float floorCoord = v_meta.z / 3.4;
        float fw = fwidth(floorCoord);
        float floorFade = 1.0 - smoothstep(0.15, 0.45, fw);
        float floorLine = smoothstep(0.04, 0.14, abs(fract(floorCoord) - 0.5));
        float facadeDetail = mix(1.0, mix(0.95, 1.0, floorLine), floorFade * smoothstep(14.5, 16.0, u_zoom));

        col = clamp(wallBase * lighting * baseAo * eaveAo * facadeDetail, 0.0, 1.0);
    }

    fragColor = vec4(col * u_opacity, u_opacity);
}
`;
    }

    constructor(options = {}) {
        this.id = options.id || SatelliteBuildingsLayer.LAYER_ID;
        this.type = 'custom';
        this.renderingMode = '3d';

        this.buildingSourceId = options.buildingSourceId || null;
        this.buildingSourceLayer = options.buildingSourceLayer || 'building';
        this.satelliteSourceId = options.satelliteSourceId || null;

        this.map = null;
        this.gl = null;
        this.program = null;
        this.loc = {};
        this.aniso = null;
        this.maxTexSize = 2048;
        this.lost = false;

        this.chunkZoom = 16;
        this.satTileTemplate = null;
        this.satMaxZoom = 18;
        this.satTemplateResolving = false;

        this.enhancementManager = options.enhancementManager || window.reittiMapEnhancements || null;
        this.suppressed3dDatasets = [];
        this.suppressed3dSignature = '';
        this.loading3dDatasets = [];

        this.chunks = new Map();       // "cx/cy" -> chunk object
        this.bitmapCache = new Map();  // "sourceId:z/x/y" -> { bitmap, usedFrame }
        this.inFlight = new Map();     // "sourceId:z/x/y" -> { controller, chunks: Set<string> }
        this.failedTiles = new Map();  // "sourceId:z/x/y" -> timestamp

        this.maxChunks = 64;
        this.maxCachedBitmaps = 640;
        this.maxConcurrentFetches = 18;

        this.opacity = 0;
        this.frame = 0;
        this.geometryDirty = true;
        this.terrainDirty = false;
        this.rebuildTimer = null;
        this.terrainTimer = null;
        this._idleRebuildPending = true;
        this._emptyRebuildRetries = 0;

        this._onMoveEnd = () => {
            this._idleRebuildPending = true;
            this._emptyRebuildRetries = 0;
            if (this.map && this.map.getZoom() > 15.001) {
                this._scheduleRebuild(60);
            }
        };
        this._onIdle = () => {
            if (!this._idleRebuildPending) return;
            this._idleRebuildPending = false;
            if (this.map && this.map.getZoom() > 15.001) {
                this._scheduleRebuild(0);
            }
        };
        this._onSourceData = (e) => {
            if (!e || !e.sourceId) return;
            if (e.sourceId === this.buildingSourceId && e.isSourceLoaded) {
                this._idleRebuildPending = true;
                this._emptyRebuildRetries = 0;
                if (this.map && this.map.getZoom() > 15.001) {
                    this._scheduleRebuild(150);
                }
            } else if (this.map?.getTerrain()?.source && e.sourceId === this.map.getTerrain().source) {
                this._scheduleTerrainRefresh(250);
            }
        };
        this._onTerrain = () => this._scheduleTerrainRefresh(80);
        this._onContextLost = () => {
            this.lost = true;
            this.program = null;
            this.chunks.clear();
        };
        this._onContextRestored = () => {
            this.lost = false;
            this.program = null;
            this.geometryDirty = true;
            this.map?.triggerRepaint();
        };
    }

    setOpacity(opacity) {
        const clamped = Math.max(0, Math.min(1, Number(opacity) || 0));
        if (Math.abs(clamped - this.opacity) < 0.001) return;
        this.opacity = clamped;
        this.map?.triggerRepaint();
    }

    onAdd(map, gl) {
        this.map = map;
        this.gl = gl;
        this.lost = false;
        this.geometryDirty = true;

        this._resolveSatelliteTemplate();

        map.on('moveend', this._onMoveEnd);
        map.on('idle', this._onIdle);
        map.on('sourcedata', this._onSourceData);
        map.on('terrain', this._onTerrain);
        map.on('webglcontextlost', this._onContextLost);
        map.on('webglcontextrestored', this._onContextRestored);

        this._scheduleRebuild(50);
    }

    onRemove(map) {
        if (this.rebuildTimer) {
            clearTimeout(this.rebuildTimer);
            this.rebuildTimer = null;
        }
        if (this.terrainTimer) {
            clearTimeout(this.terrainTimer);
            this.terrainTimer = null;
        }

        map.off('moveend', this._onMoveEnd);
        map.off('idle', this._onIdle);
        map.off('sourcedata', this._onSourceData);
        map.off('terrain', this._onTerrain);
        map.off('webglcontextlost', this._onContextLost);
        map.off('webglcontextrestored', this._onContextRestored);

        for (const entry of this.inFlight.values()) {
            entry.controller.abort();
        }
        this.inFlight.clear();

        for (const entry of this.bitmapCache.values()) {
            try { entry.bitmap?.close?.(); } catch (_) {}
        }
        this.bitmapCache.clear();

        if (this.gl && !this.lost) {
            for (const chunk of this.chunks.values()) {
                this._disposeChunkGpu(this.gl, chunk);
            }
            if (this.program) {
                this.gl.deleteProgram(this.program);
            }
        }
        this.chunks.clear();
        this.program = null;
        this.map = null;
        this.gl = null;
    }

    _scheduleRebuild(delayMs) {
        if (!this.map) return;
        if (this.rebuildTimer) clearTimeout(this.rebuildTimer);
        this.rebuildTimer = setTimeout(() => {
            this.rebuildTimer = null;
            this.geometryDirty = true;
            this.map?.triggerRepaint();
        }, delayMs);
    }

    _scheduleTerrainRefresh(delayMs) {
        if (!this.map) return;
        if (this.terrainTimer) clearTimeout(this.terrainTimer);
        this.terrainTimer = setTimeout(() => {
            this.terrainTimer = null;
            this.terrainDirty = true;
            this.geometryDirty = true;
            this.map?.triggerRepaint();
        }, delayMs);
    }

    _applySatMaxZoom(maxzoom) {
        if (typeof maxzoom !== 'number' || !Number.isFinite(maxzoom)) return;
        this.satMaxZoom = maxzoom;
        const targetChunkZoom = Math.min(16, Math.max(14, Math.floor(maxzoom) - 1));
        if (targetChunkZoom !== this.chunkZoom) {
            this.chunkZoom = targetChunkZoom;
            if (this.gl && !this.lost) {
                for (const chunk of this.chunks.values()) {
                    this._disposeChunkGpu(this.gl, chunk);
                }
            }
            this.chunks.clear();
            this.geometryDirty = true;
        }
    }

    async _resolveSatelliteTemplate() {
        if (this.satTileTemplate || this.satTemplateResolving || !this.map || !this.satelliteSourceId) return;
        const style = this.map.getStyle?.();
        const sourceDef = style?.sources?.[this.satelliteSourceId];
        if (!sourceDef) return;

        if (typeof sourceDef.maxzoom === 'number') {
            this._applySatMaxZoom(sourceDef.maxzoom);
        }
        if (Array.isArray(sourceDef.tiles) && sourceDef.tiles.length > 0) {
            this.satTileTemplate = sourceDef.tiles[0];
            this.map?.triggerRepaint();
            return;
        }
        if (sourceDef.url) {
            this.satTemplateResolving = true;
            try {
                const resp = await fetch(sourceDef.url);
                if (resp.ok) {
                    const tileJson = await resp.json();
                    if (Array.isArray(tileJson.tiles) && tileJson.tiles.length > 0) {
                        this.satTileTemplate = tileJson.tiles[0];
                    }
                    if (typeof tileJson.maxzoom === 'number') {
                        this._applySatMaxZoom(tileJson.maxzoom);
                    }
                    this.map?.triggerRepaint();
                }
            } catch (err) {
                console.warn('SatelliteBuildingsLayer: failed to resolve satellite TileJSON:', err);
            } finally {
                this.satTemplateResolving = false;
            }
        }
    }

    _initGl(gl) {
        const vs = gl.createShader(gl.VERTEX_SHADER);
        gl.shaderSource(vs, SatelliteBuildingsLayer.VERTEX_SHADER);
        gl.compileShader(vs);
        if (!gl.getShaderParameter(vs, gl.COMPILE_STATUS)) {
            throw new Error(`SatelliteBuildingsLayer VS error: ${gl.getShaderInfoLog(vs)}`);
        }

        const fs = gl.createShader(gl.FRAGMENT_SHADER);
        gl.shaderSource(fs, SatelliteBuildingsLayer.FRAGMENT_SHADER);
        gl.compileShader(fs);
        if (!gl.getShaderParameter(fs, gl.COMPILE_STATUS)) {
            throw new Error(`SatelliteBuildingsLayer FS error: ${gl.getShaderInfoLog(fs)}`);
        }

        const program = gl.createProgram();
        gl.attachShader(program, vs);
        gl.attachShader(program, fs);
        gl.linkProgram(program);
        gl.deleteShader(vs);
        gl.deleteShader(fs);
        if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
            throw new Error(`SatelliteBuildingsLayer link error: ${gl.getProgramInfoLog(program)}`);
        }

        this.program = program;
        this.loc = {
            u_matrix: gl.getUniformLocation(program, 'u_matrix'),
            u_height_scale: gl.getUniformLocation(program, 'u_height_scale'),
            u_uv_offset: gl.getUniformLocation(program, 'u_uv_offset'),
            u_uv_scale: gl.getUniformLocation(program, 'u_uv_scale'),
            u_sat: gl.getUniformLocation(program, 'u_sat'),
            u_sun_dir: gl.getUniformLocation(program, 'u_sun_dir'),
            u_opacity: gl.getUniformLocation(program, 'u_opacity'),
            u_zoom: gl.getUniformLocation(program, 'u_zoom')
        };

        const anisoExt = gl.getExtension('EXT_texture_filter_anisotropic');
        this.aniso = anisoExt
            ? { ext: anisoExt, max: Math.min(8, gl.getParameter(anisoExt.MAX_TEXTURE_MAX_ANISOTROPY_EXT)) }
            : null;
        this.maxTexSize = gl.getParameter(gl.MAX_TEXTURE_SIZE) || 2048;
    }

    static _lngLatToTile(lng, lat, z) {
        const n = 2 ** z;
        const x = ((lng + 180) / 360) * n;
        const latRad = Math.max(-85.05112878, Math.min(85.05112878, lat)) * (Math.PI / 180);
        const y = (0.5 - Math.log(Math.tan(Math.PI / 4 + latRad / 2)) / (2 * Math.PI)) * n;
        return [x, y];
    }

    static _sunDirection(bearingDeg) {
        // Matches MapLibre viewport light [1.5, 200, 40] rotated into tile space (x east, y south, z up)
        const az = ((200 + 90 + bearingDeg) * Math.PI) / 180;
        const polar = (40 * Math.PI) / 180;
        const sinP = Math.sin(polar);
        const sx = Math.cos(az) * sinP;
        const sy = Math.sin(az) * sinP;
        const sz = Math.cos(polar);
        const len = Math.hypot(sx, sy, sz) || 1;
        return [sx / len, sy / len, sz / len];
    }

    static _ringSignedArea2(ring) {
        let sum = 0;
        for (let i = 0, n = ring.length; i < n; i++) {
            const a = ring[i];
            const b = ring[(i + 1) % n];
            sum += a[0] * b[1] - b[0] * a[1];
        }
        return sum;
    }

    static _cleanRing(coords, cx, cy, z) {
        const pts = [];
        const extent = SatelliteBuildingsLayer.EXTENT;
        for (let i = 0; i < coords.length; i++) {
            const c = coords[i];
            if (!c || c.length < 2) continue;
            const [tx, ty] = SatelliteBuildingsLayer._lngLatToTile(c[0], c[1], z);
            const px = (tx - cx) * extent;
            const py = (ty - cy) * extent;
            if (pts.length > 0) {
                const prev = pts[pts.length - 1];
                if (Math.abs(prev[0] - px) < 0.05 && Math.abs(prev[1] - py) < 0.05) continue;
            }
            pts.push([px, py]);
        }
        if (pts.length > 1) {
            const first = pts[0];
            const last = pts[pts.length - 1];
            if (Math.abs(first[0] - last[0]) < 0.05 && Math.abs(first[1] - last[1]) < 0.05) {
                pts.pop();
            }
        }
        return pts;
    }

    setSuppressed3dDatasets(datasets) {
        const list = Array.isArray(datasets) ? datasets : [];
        const sig = list.map(d => d.id).sort().join(',');
        if (sig === this.suppressed3dSignature) return;
        this.suppressed3dDatasets = list;
        this.suppressed3dSignature = sig;
        if (this.gl && !this.lost) {
            for (const chunk of this.chunks.values()) {
                this._disposeChunkGpu(this.gl, chunk);
            }
        }
        this.chunks.clear();
        this.geometryDirty = true;
        this._idleRebuildPending = true;
        this._emptyRebuildRetries = 0;
        this.map?.triggerRepaint();
    }

    setLoading3dDatasets(datasets) {
        this.loading3dDatasets = Array.isArray(datasets) ? datasets : [];
    }

    _insideSuppressedBuilding3d(lng, lat) {
        if (!this.enhancementManager || this.suppressed3dDatasets.length === 0) return false;
        for (let i = 0; i < this.suppressed3dDatasets.length; i++) {
            if (this.enhancementManager.isInsideCoverage(this.suppressed3dDatasets[i], lng, lat)) {
                return true;
            }
        }
        return false;
    }

    _isChunkInsideLoadingBuilding3d(cx, cy) {
        if (!this.enhancementManager || this.loading3dDatasets.length === 0) return false;
        const n = 2 ** this.chunkZoom;
        const lng = ((cx + 0.5) / n) * 360 - 180;
        const lat = (Math.atan(Math.sinh(Math.PI * (1 - (2 * (cy + 0.5)) / n))) * 180) / Math.PI;
        for (let i = 0; i < this.loading3dDatasets.length; i++) {
            if (this.enhancementManager.isInsideCoverage(this.loading3dDatasets[i], lng, lat)) {
                return true;
            }
        }
        return false;
    }

    _rebuildVisibleChunks() {
        const forceTerrainRebuild = this.terrainDirty;
        this.geometryDirty = false;
        this.terrainDirty = false;

        if (!this.map || !this.buildingSourceId) return;
        if (this.map.getZoom() <= 15.001) return;
        if (!this.map.getSource(this.buildingSourceId)) return;

        let features;
        try {
            features = this.map.querySourceFeatures(this.buildingSourceId, {
                sourceLayer: this.buildingSourceLayer
            });
        } catch (_) {
            return;
        }
        if (!features || features.length === 0) return;

        const z = this.chunkZoom;
        const extent = SatelliteBuildingsLayer.EXTENT;
        const hasTerrain = !!this.map.getTerrain();
        const skirtMeters = hasTerrain ? -6.0 : 0.0;

        // Group deduplicated polygons into z=16 chunks
        const buckets = new Map(); // "cx/cy" -> array of { ringsLngLat, height, minHeight, centroidLng, centroidLat }
        const seen = new Set();

        for (let i = 0; i < features.length; i++) {
            const f = features[i];
            const geom = f.geometry;
            if (!geom) continue;
            const props = f.properties || {};
            if (props.hide_3d === true || props.hide_3d === 'true' || props.is_underground === true) continue;

            let height = Number(props.render_height ?? props.height);
            if (!Number.isFinite(height) || height <= 0) {
                const levels = Number(props.levels ?? props['building:levels'] ?? props.num_floors);
                height = Number.isFinite(levels) && levels > 0 ? levels * 3.0 : 6.0;
            }
            if (height < 0.5) continue;

            let minHeight = Number(props.render_min_height ?? props.min_height ?? 0);
            if (!Number.isFinite(minHeight) || minHeight < 0 || minHeight >= height) {
                minHeight = 0;
            }

            const polygons = geom.type === 'Polygon'
                ? [geom.coordinates]
                : (geom.type === 'MultiPolygon' ? geom.coordinates : null);
            if (!polygons) continue;

            for (let p = 0; p < polygons.length; p++) {
                const rings = polygons[p];
                if (!rings || !rings[0] || rings[0].length < 4) continue;

                const outer = rings[0];
                let sumLng = 0;
                let sumLat = 0;
                const count = outer.length - 1;
                if (count < 3) continue;
                for (let k = 0; k < count; k++) {
                    sumLng += outer[k][0];
                    sumLat += outer[k][1];
                }
                const cLng = sumLng / count;
                const cLat = sumLat / count;

                // Suppress fallback footprints inside regions covered by real 3D building models.
                if (this._insideSuppressedBuilding3d(cLng, cLat)) continue;

                // Deduplicate features that appear in overlapping tile buffers
                const dedupKey = `${Math.round(cLng * 2e5)},${Math.round(cLat * 2e5)},${count},${Math.round(height * 10)}`;
                if (seen.has(dedupKey)) continue;
                seen.add(dedupKey);

                const [tx, ty] = SatelliteBuildingsLayer._lngLatToTile(cLng, cLat, z);
                const cx = Math.floor(tx);
                const cy = Math.floor(ty);
                const chunkKey = `${cx}/${cy}`;
                let list = buckets.get(chunkKey);
                if (!list) {
                    list = [];
                    buckets.set(chunkKey, list);
                }
                list.push({
                    rings,
                    height,
                    minHeight,
                    centroidLng: cLng,
                    centroidLat: cLat,
                    cU: tx - cx,
                    cV: ty - cy
                });
            }
        }

        // Convert each populated chunk into interleaved GPU vertex buffer data
        for (const [chunkKey, list] of buckets.entries()) {
            const [cxStr, cyStr] = chunkKey.split('/');
            const cx = Number(cxStr);
            const cy = Number(cyStr);

            let chunk = this.chunks.get(chunkKey);
            // Fingerprint so unchanged chunks skip triangulation & VBO upload
            const signature = `${list.length}:${hasTerrain ? 1 : 0}:${this.suppressed3dSignature}:${list[0].centroidLng.toFixed(5)}:${list[list.length - 1].centroidLat.toFixed(5)}`;
            if (chunk && chunk.signature === signature && !forceTerrainRebuild) {
                chunk.usedFrame = this.frame;
                continue;
            }

            const verts = [];
            let minZ = Infinity;
            let maxZ = -Infinity;
            const pushVertex = (px, py, groundZ, relZ, nx, ny, nz, uNorm, vNorm, vFrac, isRoof, heightAboveBase) => {
                verts.push(px, py, groundZ, relZ, nx, ny, nz, uNorm, vNorm, vFrac, isRoof, heightAboveBase);
            };

            for (let b = 0; b < list.length; b++) {
                const item = list[b];
                let groundZ = 0;
                if (hasTerrain && typeof this.map.queryTerrainElevation === 'function') {
                    const elev = this.map.queryTerrainElevation([item.centroidLng, item.centroidLat]);
                    if (Number.isFinite(elev)) groundZ = elev;
                }
                const topZ = groundZ + item.height;
                const botZ = groundZ + (item.minHeight > 0 ? item.minHeight : skirtMeters);
                if (botZ < minZ) minZ = botZ;
                if (topZ > maxZ) maxZ = topZ;

                const cleanRings = [];
                for (let r = 0; r < item.rings.length; r++) {
                    const cleaned = SatelliteBuildingsLayer._cleanRing(item.rings[r], cx, cy, z);
                    if (cleaned.length < 3) continue;
                    const area2 = SatelliteBuildingsLayer._ringSignedArea2(cleaned);
                    if (Math.abs(area2) < 1e-3) continue;
                    // Outer ring: area2 > 0; hole rings: area2 < 0
                    if ((r === 0 && area2 < 0) || (r > 0 && area2 > 0)) {
                        cleaned.reverse();
                    }
                    cleanRings.push(cleaned);
                }
                if (cleanRings.length === 0) continue;

                const topRel = item.height;
                const baseRel = item.minHeight > 0 ? item.minHeight : skirtMeters;
                const wallHeight = Math.max(0.5, item.height - item.minHeight);

                // 1) Roof triangles via Earcut
                const flatCoords = [];
                const holeIndices = [];
                for (let r = 0; r < cleanRings.length; r++) {
                    if (r > 0) holeIndices.push(flatCoords.length / 2);
                    const ring = cleanRings[r];
                    for (let k = 0; k < ring.length; k++) {
                        flatCoords.push(ring[k][0], ring[k][1]);
                    }
                }

                const triIndices = SatelliteBuildingsLayer._earcut(flatCoords, holeIndices.length > 0 ? holeIndices : null);
                for (let t = 0; t < triIndices.length; t += 3) {
                    const i0 = triIndices[t] * 2;
                    const i1 = triIndices[t + 1] * 2;
                    const i2 = triIndices[t + 2] * 2;
                    const x0 = flatCoords[i0], y0 = flatCoords[i0 + 1];
                    const x1 = flatCoords[i1], y1 = flatCoords[i1 + 1];
                    const x2 = flatCoords[i2], y2 = flatCoords[i2 + 1];

                    pushVertex(x0, y0, groundZ, topRel, 0, 0, 1, x0 / extent, y0 / extent, 1, 1, wallHeight);
                    pushVertex(x1, y1, groundZ, topRel, 0, 0, 1, x1 / extent, y1 / extent, 1, 1, wallHeight);
                    pushVertex(x2, y2, groundZ, topRel, 0, 0, 1, x2 / extent, y2 / extent, 1, 1, wallHeight);
                }

                // 2) Extruded walls for outer ring + courtyard holes
                for (let r = 0; r < cleanRings.length; r++) {
                    const ring = cleanRings[r];
                    const len = ring.length;
                    for (let k = 0; k < len; k++) {
                        const a = ring[k];
                        const bPt = ring[(k + 1) % len];
                        const dx = bPt[0] - a[0];
                        const dy = bPt[1] - a[1];
                        const segLen = Math.hypot(dx, dy);
                        if (segLen < 0.05) continue;

                        const nx = dy / segLen;
                        const ny = -dx / segLen;

                        // Sample roof color at building centroid so walls have a uniform, streak-free facade tone
                        const cu = item.cU;
                        const cv = item.cV;

                        // Triangle 1: aTop -> bTop -> bBase
                        pushVertex(a[0], a[1], groundZ, topRel, nx, ny, 0, cu, cv, 1, 0, wallHeight);
                        pushVertex(bPt[0], bPt[1], groundZ, topRel, nx, ny, 0, cu, cv, 1, 0, wallHeight);
                        pushVertex(bPt[0], bPt[1], groundZ, baseRel, nx, ny, 0, cu, cv, 0, 0, 0);

                        // Triangle 2: aTop -> bBase -> aBase
                        pushVertex(a[0], a[1], groundZ, topRel, nx, ny, 0, cu, cv, 1, 0, wallHeight);
                        pushVertex(bPt[0], bPt[1], groundZ, baseRel, nx, ny, 0, cu, cv, 0, 0, 0);
                        pushVertex(a[0], a[1], groundZ, baseRel, nx, ny, 0, cu, cv, 0, 0, 0);
                    }
                }
            }

            if (verts.length === 0) continue;

            if (!chunk) {
                chunk = {
                    key: chunkKey,
                    cx,
                    cy,
                    vao: null,
                    vbo: null,
                    vertexCount: 0,
                    pendingData: null,
                    satTex: null,
                    satGrid: null,
                    uploadedSubtiles: new Set(),
                    signature: '',
                    minZ: 0,
                    maxZ: 60,
                    usedFrame: this.frame
                };
                this.chunks.set(chunkKey, chunk);
            }
            chunk.pendingData = new Float32Array(verts);
            chunk.vertexCount = verts.length / 12;
            chunk.signature = signature;
            chunk.minZ = Number.isFinite(minZ) ? minZ : 0;
            chunk.maxZ = Number.isFinite(maxZ) ? maxZ : 60;
            chunk.usedFrame = this.frame;
        }
    }

    _uploadChunkGeometry(gl, chunk) {
        if (!chunk.pendingData) return;
        if (!chunk.vao) {
            chunk.vao = gl.createVertexArray();
        }
        if (!chunk.vbo) {
            chunk.vbo = gl.createBuffer();
        }

        const stride = 12 * 4;
        gl.bindVertexArray(chunk.vao);
        gl.bindBuffer(gl.ARRAY_BUFFER, chunk.vbo);
        gl.bufferData(gl.ARRAY_BUFFER, chunk.pendingData, gl.STATIC_DRAW);

        // 0: a_xy (vec2)
        gl.enableVertexAttribArray(0);
        gl.vertexAttribPointer(0, 2, gl.FLOAT, false, stride, 0);
        // 1: a_z (vec2)
        gl.enableVertexAttribArray(1);
        gl.vertexAttribPointer(1, 2, gl.FLOAT, false, stride, 2 * 4);
        // 2: a_normal (vec3)
        gl.enableVertexAttribArray(2);
        gl.vertexAttribPointer(2, 3, gl.FLOAT, false, stride, 4 * 4);
        // 3: a_uv_xy (vec2)
        gl.enableVertexAttribArray(3);
        gl.vertexAttribPointer(3, 2, gl.FLOAT, false, stride, 7 * 4);
        // 4: a_meta (vec3)
        gl.enableVertexAttribArray(4);
        gl.vertexAttribPointer(4, 3, gl.FLOAT, false, stride, 9 * 4);

        gl.bindVertexArray(null);
        chunk.pendingData = null;
    }

    _desiredChunkSubZoom(chunk, zoom, chunkDist) {
        const baseZ = Math.min(this.satMaxZoom, this.chunkZoom);
        if (zoom < 16.2) {
            // At z15-16.2 MapLibre's ground layer is z15-z16; matching z16 avoids fetching thousands
            // of oversampled z18 tiles for tiny distant buildings and reuses MapLibre's HTTP cache.
            return baseZ;
        }
        if (zoom < 17.2) {
            return chunkDist <= 3.5 ? Math.min(this.satMaxZoom, this.chunkZoom + 1) : baseZ;
        }
        // Close-up (zoom >= 17.2): step up to +2 zoom levels (e.g. z18 on z16 chunks = 4x sharper
        // rooftops) on nearby chunks covered by high-resolution regional orthoimagery.
        if (chunkDist <= 2.5 && this.enhancementManager && this.enhancementManager.hasLoaded()) {
            const regional = this.enhancementManager.getImageryForTile(this.chunkZoom, chunk.cx, chunk.cy);
            if (regional.length > 0 && (regional[0].maxZoom ?? 0) >= this.chunkZoom + 2) {
                const hiFactor = 4; // 2^(+2)
                const hiPx = (hiFactor + 2) * SatelliteBuildingsLayer.SUBTILE_PX; // 6 * 256 = 1536
                if (hiPx <= this.maxTexSize) {
                    return Math.min(regional[0].maxZoom, this.chunkZoom + 2);
                }
            }
        }
        if (chunkDist <= 4.5) {
            return Math.min(this.satMaxZoom, this.chunkZoom + 1);
        }
        return baseZ;
    }

    _ensureChunkTexture(gl, chunk, zoom, chunkDist) {
        const desiredSubZ = this._desiredChunkSubZoom(chunk, zoom, chunkDist);
        let subZ = desiredSubZ;

        if (chunk.satTex && chunk.satGrid) {
            const currentSubZ = chunk.satGrid.subZ;
            // Upgrade smoothly when zooming in closer; keep existing higher-res textures when
            // zooming slightly out to avoid flashing or re-fetching, only downgrading distant
            // 1536px chunks once zoomed well back out (< 16.0).
            const shouldDowngrade = currentSubZ >= this.chunkZoom + 2 && zoom < 16.0 && chunkDist > 3.5;
            if (desiredSubZ <= currentSubZ && !shouldDowngrade) {
                subZ = currentSubZ;
            } else if (desiredSubZ !== currentSubZ) {
                gl.deleteTexture(chunk.satTex);
                chunk.satTex = null;
                chunk.satGrid = null;
                chunk.uploadedSubtiles.clear();
            }
        }

        const factor = Math.max(1, 2 ** (subZ - this.chunkZoom)); // 4 for regional hi-res, 2 for standard, 1 for z16
        const pad = 1; // 1 sub-tile padding on every side handles buildings straddling chunk edges
        const gridDim = factor + pad * 2; // 6x6 (1536px), 4x4 (1024px), or 3x3 (768px)
        const texPx = gridDim * SatelliteBuildingsLayer.SUBTILE_PX;

        if (!chunk.satTex) {
            const tex = gl.createTexture();
            gl.activeTexture(gl.TEXTURE0);
            gl.bindTexture(gl.TEXTURE_2D, tex);
            gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
            gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
            gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4);
            // Zero-initialized RGBA8: alpha = 0 indicates unloaded sub-tiles so shader falls back cleanly
            gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, texPx, texPx, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(texPx * texPx * 4));
            gl.generateMipmap(gl.TEXTURE_2D);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
            if (this.aniso) {
                gl.texParameterf(gl.TEXTURE_2D, this.aniso.ext.TEXTURE_MAX_ANISOTROPY_EXT, this.aniso.max);
            }
            gl.bindTexture(gl.TEXTURE_2D, null);

            chunk.satTex = tex;
            chunk.satGrid = {
                subZ,
                factor,
                pad,
                gridDim,
                baseX: chunk.cx * factor - pad,
                baseY: chunk.cy * factor - pad,
                uvScale: factor / gridDim,
                uvOffset: pad / gridDim
            };
        }

        if (!this.satTileTemplate) return;

        // Avoid competing with actively-loading regional 3D Tiles for HTTP connections: still
        // upload any roof bitmaps already in memory, but skip initiating new network fetches for
        // chunks that are about to be replaced by incoming 3D Tiles.
        const deferNetworkFetch = this._isChunkInsideLoadingBuilding3d(chunk.cx, chunk.cy);

        const g = chunk.satGrid;
        const maxTile = (2 ** g.subZ) - 1;
        const subPx = SatelliteBuildingsLayer.SUBTILE_PX;
        let uploadedAny = false;

        for (let dy = 0; dy < g.gridDim; dy++) {
            const ty = g.baseY + dy;
            if (ty < 0 || ty > maxTile) continue;
            for (let dx = 0; dx < g.gridDim; dx++) {
                const tx = ((g.baseX + dx) % (maxTile + 1) + (maxTile + 1)) % (maxTile + 1);
                const candidates = this._candidateTiles(g.subZ, tx, ty);
                if (candidates.length === 0) continue;

                // Skip if the highest-priority candidate is already uploaded, or if any candidate is
                // uploaded and higher-priority candidates recently failed.
                const topCandidate = candidates[0];
                if (chunk.uploadedSubtiles.has(topCandidate.key)) continue;

                // Pick the highest-priority candidate already cached in memory.
                let uploadCandidate = null;
                for (let cIdx = 0; cIdx < candidates.length; cIdx++) {
                    const candidate = candidates[cIdx];
                    if (chunk.uploadedSubtiles.has(candidate.key)) {
                        // Already displaying this candidate; only upgrade if a higher-priority one is ready.
                        break;
                    }
                    if (this.bitmapCache.has(candidate.key)) {
                        uploadCandidate = candidate;
                        break;
                    }
                }

                if (uploadCandidate) {
                    const cached = this.bitmapCache.get(uploadCandidate.key);
                    if (cached) {
                        cached.usedFrame = this.frame;
                        if (!uploadedAny) {
                            gl.activeTexture(gl.TEXTURE0);
                            gl.bindTexture(gl.TEXTURE_2D, chunk.satTex);
                            gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
                            gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
                            uploadedAny = true;
                        }
                        gl.texSubImage2D(
                            gl.TEXTURE_2D,
                            0,
                            dx * subPx,
                            dy * subPx,
                            gl.RGBA,
                            gl.UNSIGNED_BYTE,
                            cached.bitmap
                        );
                        chunk.uploadedSubtiles.add(uploadCandidate.key);
                    }
                } else {
                    const alreadyHasFallback = candidates.some(c => chunk.uploadedSubtiles.has(c.key));
                    const fetchList = alreadyHasFallback
                        ? candidates.slice(0, candidates.findIndex(c => chunk.uploadedSubtiles.has(c.key)))
                        : candidates;
                    if (fetchList.length > 0 && !deferNetworkFetch) {
                        const isCore = dx >= g.pad && dx < g.pad + g.factor && dy >= g.pad && dy < g.pad + g.factor;
                        this._requestSatelliteSubtile(g.subZ, tx, ty, fetchList, chunk.key, isCore);
                    }
                }
            }
        }

        if (uploadedAny) {
            gl.generateMipmap(gl.TEXTURE_2D);
            gl.bindTexture(gl.TEXTURE_2D, null);
        }
    }

    /**
     * Ordered candidate imagery sources covering tile (z, x, y): highest-priority regional
     * orthoimagery first, then the global satellite template as the final fallback.
     */
    _candidateTiles(z, x, y) {
        const result = [];
        const seen = new Set();
        if (this.enhancementManager && this.enhancementManager.hasLoaded()) {
            const regional = this.enhancementManager.getImageryForTile(z, x, y);
            for (let i = 0; i < regional.length; i++) {
                const ds = regional[i];
                if (ds && ds.url && !seen.has(ds.url)) {
                    seen.add(ds.url);
                    result.push({ id: ds.id, url: ds.url, color: ds.color || null, key: `${ds.id}:${z}/${x}/${y}` });
                }
            }
        }
        if (this.satTileTemplate && !seen.has(this.satTileTemplate)) {
            result.push({ id: 'global', url: this.satTileTemplate, color: null, key: `global:${z}/${x}/${y}` });
        }
        return result;
    }

    _expandTileUrl(z, x, y, template) {
        const tpl = template || this.satTileTemplate;
        if (!tpl) return null;
        return tpl
            .replace(/\{z\}/gi, String(z))
            .replace(/\{x\}/gi, String(x))
            .replace(/\{y\}/gi, String(y))
            .replace(/\{s\}/gi, ['a', 'b', 'c'][(x + y) % 3]);
    }

    _requestSatelliteSubtile(z, x, y, candidates, chunkKey, isCore) {
        if (!candidates || candidates.length === 0) return;
        const activeKey = candidates[0].key;
        if (this.inFlight.has(activeKey)) {
            this.inFlight.get(activeKey).chunks.add(chunkKey);
            return;
        }
        const failUntil = this.failedTiles.get(activeKey);
        if (failUntil && Date.now() < failUntil) return;

        // Leave concurrency headroom so core tiles never starve behind border tiles
        const limit = isCore ? this.maxConcurrentFetches : Math.max(4, this.maxConcurrentFetches - 4);
        if (this.inFlight.size >= limit) return;

        const controller = new AbortController();
        const entry = { controller, chunks: new Set([chunkKey]) };
        this.inFlight.set(activeKey, entry);

        // Try candidates in order (regional first, global fallback last), caching the first that
        // resolves successfully under its own source-prefixed key.
        const attempt = (index) => {
            const candidate = candidates[index];
            if (!candidate) {
                this.inFlight.delete(activeKey);
                return;
            }
            const url = this._expandTileUrl(z, x, y, candidate.url);
            if (!url) {
                attempt(index + 1);
                return;
            }
            fetch(url, { signal: controller.signal, mode: 'cors' })
                .then(resp => {
                    if (!resp.ok) {
                        const err = new Error(`HTTP ${resp.status}`);
                        err.status = resp.status;
                        throw err;
                    }
                    return resp.blob();
                })
                .then(blob => this._decodeSubtileBitmap(blob, candidate.color))
                .then(bitmap => {
                    this.inFlight.delete(activeKey);
                    if (!this.map) {
                        bitmap.close?.();
                        return;
                    }
                    this.bitmapCache.set(candidate.key, { bitmap, usedFrame: this.frame });
                    this._trimBitmapCache();
                    this.map.triggerRepaint();
                })
                .catch(err => {
                    if (err?.name === 'AbortError') {
                        this.inFlight.delete(activeKey);
                        return;
                    }
                    // 404 from the enhancement proxy means outside coverage — skip for the session;
                    // transient errors back off for 5 minutes.
                    const retryAfterMs = err?.status === 404 ? Number.POSITIVE_INFINITY : 300000;
                    this.failedTiles.set(candidate.key, Date.now() + retryAfterMs);
                    attempt(index + 1);
                });
        };
        attempt(0);
    }

    async _decodeSubtileBitmap(blob, color = null) {
        const size = SatelliteBuildingsLayer.SUBTILE_PX;
        const needsColor = typeof MapEnhancementsManager !== 'undefined'
            && MapEnhancementsManager.hasRasterColor(color);
        if (!needsColor) {
            try {
                const bm = await createImageBitmap(blob, {
                    resizeWidth: size,
                    resizeHeight: size,
                    resizeQuality: 'medium'
                });
                if (bm.width === size && bm.height === size) return bm;
                bm.close?.();
            } catch (_) {
                // Fallback for browsers that ignore createImageBitmap resize options
            }
        }
        const raw = await createImageBitmap(blob);
        if (!needsColor && raw.width === size && raw.height === size) return raw;
        const canvas = document.createElement('canvas');
        canvas.width = size;
        canvas.height = size;
        const ctx = canvas.getContext('2d', { willReadFrequently: needsColor });
        ctx.drawImage(raw, 0, 0, size, size);
        raw.close?.();
        if (needsColor) {
            MapEnhancementsManager.applyRasterColorToCanvas(canvas, ctx, color);
        }
        return createImageBitmap(canvas);
    }

    _trimBitmapCache() {
        if (this.bitmapCache.size <= this.maxCachedBitmaps) return;
        const entries = [...this.bitmapCache.entries()].sort((a, b) => a[1].usedFrame - b[1].usedFrame);
        const dropCount = this.bitmapCache.size - Math.round(this.maxCachedBitmaps * 0.8);
        for (let i = 0; i < dropCount; i++) {
            const [key, val] = entries[i];
            try { val.bitmap?.close?.(); } catch (_) {}
            this.bitmapCache.delete(key);
        }
    }

    _evictOldChunks(gl) {
        if (this.chunks.size <= this.maxChunks) return;
        const entries = [...this.chunks.values()]
            .filter(c => c.usedFrame !== this.frame)
            .sort((a, b) => a.usedFrame - b.usedFrame);
        for (const chunk of entries) {
            if (this.chunks.size <= this.maxChunks) break;
            this._disposeChunkGpu(gl, chunk);
            this.chunks.delete(chunk.key);
        }
    }

    _disposeChunkGpu(gl, chunk) {
        if (chunk.vao) gl.deleteVertexArray(chunk.vao);
        if (chunk.vbo) gl.deleteBuffer(chunk.vbo);
        if (chunk.satTex) gl.deleteTexture(chunk.satTex);
        chunk.vao = null;
        chunk.vbo = null;
        chunk.satTex = null;
    }

    static _isChunkInFrustum(m, minZ, maxZ) {
        if (!m) return false;
        const ext = SatelliteBuildingsLayer.EXTENT;
        const z0 = minZ - 5;
        const z1 = maxZ + 5;
        const margin = 1.08;
        let allLeft = true;
        let allRight = true;
        let allBottom = true;
        let allTop = true;
        let allBehind = true;

        for (let ix = 0; ix < 2; ix++) {
            const x = ix ? ext : 0;
            for (let iy = 0; iy < 2; iy++) {
                const y = iy ? ext : 0;
                for (let iz = 0; iz < 2; iz++) {
                    const z = iz ? z1 : z0;
                    const cx = m[0] * x + m[4] * y + m[8] * z + m[12];
                    const cy = m[1] * x + m[5] * y + m[9] * z + m[13];
                    const cw = m[3] * x + m[7] * y + m[11] * z + m[15];
                    if (cw > 0) allBehind = false;
                    const mw = margin * cw;
                    if (cx + mw >= 0) allLeft = false;
                    if (mw - cx >= 0) allRight = false;
                    if (cy + mw >= 0) allBottom = false;
                    if (mw - cy >= 0) allTop = false;
                    if (!allBehind && !allLeft && !allRight && !allBottom && !allTop) return true;
                }
            }
        }
        return false;
    }

    render(gl, options) {
        if (!this.map || this.lost || this.opacity <= 0.001) return;

        const zoom = this.map.getZoom();
        const heightScale = Math.max(0, Math.min(1, (zoom - 15) / 1.0));
        if (zoom < 15 || heightScale <= 0.001) return;

        // Skip while in globe projection transition (at z >= 13 MapLibre is flat mercator)
        if (options?.defaultProjectionData?.projectionTransition > 0.01) return;

        if (!this.program) {
            try {
                this._initGl(gl);
            } catch (err) {
                console.error('SatelliteBuildingsLayer init failed:', err);
                return;
            }
        }

        if (!this.satTileTemplate && !this.satTemplateResolving) {
            this._resolveSatelliteTemplate();
        }
        if (this.enhancementManager) {
            this.enhancementManager.ensureLoaded();
        }

        this.frame++;
        if (this.geometryDirty) {
            this._rebuildVisibleChunks();
        }

        // Determine currently visible chunks intersecting the camera frustum, prioritized closest to
        // camera center first so central buildings texture immediately.
        const bounds = this.map.getBounds();
        const center = this.map.getCenter();
        const [centerTx, centerTy] = SatelliteBuildingsLayer._lngLatToTile(center.lng, center.lat, this.chunkZoom);
        const [minTx, minTy] = SatelliteBuildingsLayer._lngLatToTile(bounds.getWest(), bounds.getNorth(), this.chunkZoom);
        const [maxTx, maxTy] = SatelliteBuildingsLayer._lngLatToTile(bounds.getEast(), bounds.getSouth(), this.chunkZoom);
        const x0 = Math.floor(minTx) - 1;
        const x1 = Math.floor(maxTx) + 1;
        const y0 = Math.floor(minTy) - 1;
        const y1 = Math.floor(maxTy) + 1;

        const visibleItems = [];
        for (const chunk of this.chunks.values()) {
            if (chunk.cx < x0 || chunk.cx > x1 || chunk.cy < y0 || chunk.cy > y1) continue;
            if (chunk.vertexCount <= 0 && !chunk.pendingData) continue;

            const proj = options.getProjectionData({
                tileID: { canonical: { z: this.chunkZoom, x: chunk.cx, y: chunk.cy }, wrap: 0 },
                aligned: false,
                applyGlobeMatrix: false,
                applyTerrainMatrix: false
            });
            if (!proj?.mainMatrix || !SatelliteBuildingsLayer._isChunkInFrustum(proj.mainMatrix, chunk.minZ ?? 0, chunk.maxZ ?? 60)) {
                continue;
            }

            if (chunk.pendingData) {
                this._uploadChunkGeometry(gl, chunk);
            }
            if (chunk.vao && chunk.vertexCount > 0) {
                chunk.usedFrame = this.frame;
                const distSq = (chunk.cx + 0.5 - centerTx) ** 2 + (chunk.cy + 0.5 - centerTy) ** 2;
                visibleItems.push({ chunk, mainMatrix: proj.mainMatrix, dist: Math.sqrt(distSq), distSq });
            }
        }

        visibleItems.sort((a, b) => a.distSq - b.distSq);

        for (let i = 0; i < visibleItems.length; i++) {
            this._ensureChunkTexture(gl, visibleItems[i].chunk, zoom, visibleItems[i].dist);
        }

        if (visibleItems.length === 0) {
            if (!this.rebuildTimer && this._emptyRebuildRetries < 3) {
                this._emptyRebuildRetries++;
                this._scheduleRebuild(200);
            }
            return;
        }
        this._emptyRebuildRetries = 0;

        const sunDir = SatelliteBuildingsLayer._sunDirection(this.map.getBearing());

        gl.useProgram(this.program);
        gl.uniform1f(this.loc.u_height_scale, heightScale);
        gl.uniform1i(this.loc.u_sat, 0);
        gl.uniform3f(this.loc.u_sun_dir, sunDir[0], sunDir[1], sunDir[2]);
        gl.uniform1f(this.loc.u_opacity, this.opacity);
        gl.uniform1f(this.loc.u_zoom, zoom);

        gl.enable(gl.DEPTH_TEST);
        gl.depthFunc(gl.LEQUAL);
        gl.disable(gl.CULL_FACE);
        gl.disable(gl.STENCIL_TEST);
        gl.enable(gl.BLEND);
        gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);

        const drawAll = (writeColor) => {
            gl.colorMask(writeColor, writeColor, writeColor, writeColor);
            for (let i = 0; i < visibleItems.length; i++) {
                const { chunk, mainMatrix } = visibleItems[i];
                if (!chunk.satGrid) continue;

                gl.uniformMatrix4fv(this.loc.u_matrix, false, mainMatrix);
                gl.uniform2f(this.loc.u_uv_offset, chunk.satGrid.uvOffset, chunk.satGrid.uvOffset);
                gl.uniform2f(this.loc.u_uv_scale, chunk.satGrid.uvScale, chunk.satGrid.uvScale);

                if (writeColor) {
                    gl.activeTexture(gl.TEXTURE0);
                    gl.bindTexture(gl.TEXTURE_2D, chunk.satTex);
                }
                gl.bindVertexArray(chunk.vao);
                gl.drawArrays(gl.TRIANGLES, 0, chunk.vertexCount);
            }
        };

        // Two-pass depth pre-pass when semi-transparent prevents overlapping interior wall artifacts
        if (this.opacity >= 0.995) {
            gl.depthMask(true);
            drawAll(true);
        } else {
            gl.depthMask(true);
            drawAll(false);
            gl.depthMask(false);
            drawAll(true);
            gl.depthMask(true);
        }

        gl.colorMask(true, true, true, true);
        gl.bindVertexArray(null);
        gl.bindTexture(gl.TEXTURE_2D, null);
        gl.useProgram(null);

        this._evictOldChunks(gl);
    }

    // -------------------------------------------------------------------------
    // Compact Earcut polygon triangulator (handles concave polygons & holes)
    // -------------------------------------------------------------------------
    static _earcut(data, holeIndices) {
        const hasHoles = holeIndices && holeIndices.length > 0;
        const outerLen = hasHoles ? holeIndices[0] * 2 : data.length;
        let outerNode = SatelliteBuildingsLayer._linkedList(data, 0, outerLen, true);
        const triangles = [];

        if (!outerNode || outerNode.next === outerNode.prev) return triangles;

        if (hasHoles) {
            outerNode = SatelliteBuildingsLayer._eliminateHoles(data, holeIndices, outerNode);
        }

        SatelliteBuildingsLayer._earcutLinked(outerNode, triangles, 0);
        return triangles;
    }

    static _createNode(i, x, y) {
        return { i, x, y, prev: null, next: null, steiner: false };
    }

    static _insertNode(i, x, y, last) {
        const p = SatelliteBuildingsLayer._createNode(i, x, y);
        if (!last) {
            p.prev = p;
            p.next = p;
        } else {
            p.next = last.next;
            p.prev = last;
            last.next.prev = p;
            last.next = p;
        }
        return p;
    }

    static _removeNode(p) {
        p.next.prev = p.prev;
        p.prev.next = p.next;
    }

    static _signedArea(data, start, end) {
        let sum = 0;
        for (let i = start, j = end - 2; i < end; i += 2) {
            sum += (data[j] - data[i]) * (data[i + 1] + data[j + 1]);
            j = i;
        }
        return sum;
    }

    static _linkedList(data, start, end, clockwise) {
        let last = null;
        if (clockwise === (SatelliteBuildingsLayer._signedArea(data, start, end) > 0)) {
            for (let i = start; i < end; i += 2) {
                last = SatelliteBuildingsLayer._insertNode(i / 2, data[i], data[i + 1], last);
            }
        } else {
            for (let i = end - 2; i >= start; i -= 2) {
                last = SatelliteBuildingsLayer._insertNode(i / 2, data[i], data[i + 1], last);
            }
        }
        if (last && SatelliteBuildingsLayer._equals(last, last.next)) {
            SatelliteBuildingsLayer._removeNode(last);
            last = last.next;
        }
        return last;
    }

    static _filterPoints(start, end) {
        if (!start) return start;
        if (!end) end = start;
        let p = start;
        let again;
        do {
            again = false;
            if (!p.steiner && (SatelliteBuildingsLayer._equals(p, p.next) || SatelliteBuildingsLayer._area(p.prev, p, p.next) === 0)) {
                SatelliteBuildingsLayer._removeNode(p);
                p = end = p.prev;
                if (p === p.next) break;
                again = true;
            } else {
                p = p.next;
            }
        } while (again || p !== end);
        return end;
    }

    static _earcutLinked(ear, triangles, pass) {
        if (!ear) return;
        let stop = ear;
        let prev, next;

        while (ear.prev !== ear.next) {
            prev = ear.prev;
            next = ear.next;

            if (SatelliteBuildingsLayer._isEar(ear)) {
                triangles.push(prev.i, ear.i, next.i);
                SatelliteBuildingsLayer._removeNode(ear);
                ear = next.next;
                stop = next.next;
                continue;
            }

            ear = next;
            if (ear === stop) {
                if (!pass) {
                    SatelliteBuildingsLayer._earcutLinked(SatelliteBuildingsLayer._filterPoints(ear), triangles, 1);
                } else if (pass === 1) {
                    ear = SatelliteBuildingsLayer._cureLocalIntersections(SatelliteBuildingsLayer._filterPoints(ear), triangles);
                    SatelliteBuildingsLayer._earcutLinked(ear, triangles, 2);
                } else if (pass === 2) {
                    SatelliteBuildingsLayer._splitEarcut(ear, triangles);
                }
                break;
            }
        }
    }

    static _isEar(ear) {
        const a = ear.prev;
        const b = ear;
        const c = ear.next;
        if (SatelliteBuildingsLayer._area(a, b, c) >= 0) return false;

        const ax = a.x, bx = b.x, cx = c.x;
        const ay = a.y, by = b.y, cy = c.y;
        const x0 = ax < bx ? (ax < cx ? ax : cx) : (bx < cx ? bx : cx);
        const y0 = ay < by ? (ay < cy ? ay : cy) : (by < cy ? by : cy);
        const x1 = ax > bx ? (ax > cx ? ax : cx) : (bx > cx ? bx : cx);
        const y1 = ay > by ? (ay > cy ? ay : cy) : (by > cy ? by : cy);

        let p = c.next;
        while (p !== a) {
            if (p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1 &&
                SatelliteBuildingsLayer._pointInTriangle(ax, ay, bx, by, cx, cy, p.x, p.y) &&
                SatelliteBuildingsLayer._area(p.prev, p, p.next) >= 0) {
                return false;
            }
            p = p.next;
        }
        return true;
    }

    static _cureLocalIntersections(start, triangles) {
        let p = start;
        do {
            const a = p.prev;
            const b = p.next.next;
            if (!SatelliteBuildingsLayer._equals(a, b) &&
                SatelliteBuildingsLayer._intersects(a, p, p.next, b) &&
                SatelliteBuildingsLayer._locallyInside(a, b) &&
                SatelliteBuildingsLayer._locallyInside(b, a)) {
                triangles.push(a.i, p.i, b.i);
                SatelliteBuildingsLayer._removeNode(p);
                SatelliteBuildingsLayer._removeNode(p.next);
                p = start = b;
            }
            p = p.next;
        } while (p !== start);
        return SatelliteBuildingsLayer._filterPoints(p);
    }

    static _splitEarcut(start, triangles) {
        let a = start;
        do {
            let b = a.next.next;
            while (b !== a.prev) {
                if (a.i !== b.i && SatelliteBuildingsLayer._isValidDiagonal(a, b)) {
                    let c = SatelliteBuildingsLayer._splitPolygon(a, b);
                    a = SatelliteBuildingsLayer._filterPoints(a, a.next);
                    c = SatelliteBuildingsLayer._filterPoints(c, c.next);
                    SatelliteBuildingsLayer._earcutLinked(a, triangles, 0);
                    SatelliteBuildingsLayer._earcutLinked(c, triangles, 0);
                    return;
                }
                b = b.next;
            }
            a = a.next;
        } while (a !== start);
    }

    static _eliminateHoles(data, holeIndices, outerNode) {
        const queue = [];
        for (let i = 0, len = holeIndices.length; i < len; i++) {
            const start = holeIndices[i] * 2;
            const end = i < len - 1 ? holeIndices[i + 1] * 2 : data.length;
            const list = SatelliteBuildingsLayer._linkedList(data, start, end, false);
            if (list === list.next) list.steiner = true;
            queue.push(SatelliteBuildingsLayer._getLeftmost(list));
        }
        queue.sort((a, b) => a.x - b.x);
        for (let i = 0; i < queue.length; i++) {
            outerNode = SatelliteBuildingsLayer._eliminateHole(queue[i], outerNode);
        }
        return outerNode;
    }

    static _eliminateHole(hole, outerNode) {
        const bridge = SatelliteBuildingsLayer._findHoleBridge(hole, outerNode);
        if (!bridge) return outerNode;
        const bridgeReverse = SatelliteBuildingsLayer._splitPolygon(bridge, hole);
        SatelliteBuildingsLayer._filterPoints(bridgeReverse, bridgeReverse.next);
        return SatelliteBuildingsLayer._filterPoints(bridge, bridge.next);
    }

    static _findHoleBridge(hole, outerNode) {
        let p = outerNode;
        const hx = hole.x;
        const hy = hole.y;
        let qx = -Infinity;
        let m = null;

        do {
            if (hy <= p.y && hy >= p.next.y && p.next.y !== p.y) {
                const x = p.x + ((hy - p.y) * (p.next.x - p.x)) / (p.next.y - p.y);
                if (x <= hx && x > qx) {
                    qx = x;
                    m = p.x < p.next.x ? p : p.next;
                    if (x === hx) return m;
                }
            }
            p = p.next;
        } while (p !== outerNode);

        if (!m) return null;

        const stop = m;
        const mx = m.x;
        const my = m.y;
        let tanMin = Infinity;
        p = m;

        do {
            if (hx >= p.x && p.x >= mx && hx !== p.x &&
                SatelliteBuildingsLayer._pointInTriangle(hy < my ? hx : qx, hy, mx, my, hy < my ? qx : hx, hy, p.x, p.y)) {
                const tan = Math.abs(hy - p.y) / (hx - p.x);
                if (SatelliteBuildingsLayer._locallyInside(p, hole) &&
                    (tan < tanMin || (tan === tanMin && (p.x > m.x || (p.x === m.x && SatelliteBuildingsLayer._sectorContainsSector(m, p)))))) {
                    m = p;
                    tanMin = tan;
                }
            }
            p = p.next;
        } while (p !== stop);

        return m;
    }

    static _sectorContainsSector(m, p) {
        return SatelliteBuildingsLayer._area(m.prev, m, p.prev) < 0 && SatelliteBuildingsLayer._area(p.next, m, m.next) < 0;
    }

    static _getLeftmost(start) {
        let p = start;
        let leftmost = start;
        do {
            if (p.x < leftmost.x || (p.x === leftmost.x && p.y < leftmost.y)) leftmost = p;
            p = p.next;
        } while (p !== start);
        return leftmost;
    }

    static _pointInTriangle(ax, ay, bx, by, cx, cy, px, py) {
        return (cx - px) * (ay - py) >= (ax - px) * (cy - py) &&
            (ax - px) * (by - py) >= (bx - px) * (ay - py) &&
            (bx - px) * (cy - py) >= (cx - px) * (by - py);
    }

    static _isValidDiagonal(a, b) {
        return a.next.i !== b.i && a.prev.i !== b.i && !SatelliteBuildingsLayer._intersectsPolygon(a, b) &&
            ((SatelliteBuildingsLayer._locallyInside(a, b) && SatelliteBuildingsLayer._locallyInside(b, a) && SatelliteBuildingsLayer._middleInside(a, b) &&
                (SatelliteBuildingsLayer._area(a.prev, a, b.prev) || SatelliteBuildingsLayer._area(a, b.prev, b))) ||
                (SatelliteBuildingsLayer._equals(a, b) && SatelliteBuildingsLayer._area(a.prev, a, a.next) > 0 && SatelliteBuildingsLayer._area(b.prev, b, b.next) > 0));
    }

    static _area(p, q, r) {
        return (q.y - p.y) * (r.x - q.x) - (q.x - p.x) * (r.y - q.y);
    }

    static _equals(p1, p2) {
        return p1.x === p2.x && p1.y === p2.y;
    }

    static _sign(num) {
        return num > 0 ? 1 : num < 0 ? -1 : 0;
    }

    static _onSegment(p, q, r) {
        return q.x <= Math.max(p.x, r.x) && q.x >= Math.min(p.x, r.x) &&
            q.y <= Math.max(p.y, r.y) && q.y >= Math.min(p.y, r.y);
    }

    static _intersects(p1, q1, p2, q2) {
        const o1 = SatelliteBuildingsLayer._sign(SatelliteBuildingsLayer._area(p1, q1, p2));
        const o2 = SatelliteBuildingsLayer._sign(SatelliteBuildingsLayer._area(p1, q1, q2));
        const o3 = SatelliteBuildingsLayer._sign(SatelliteBuildingsLayer._area(p2, q2, p1));
        const o4 = SatelliteBuildingsLayer._sign(SatelliteBuildingsLayer._area(p2, q2, q1));
        if (o1 !== o2 && o3 !== o4) return true;
        if (o1 === 0 && SatelliteBuildingsLayer._onSegment(p1, p2, q1)) return true;
        if (o2 === 0 && SatelliteBuildingsLayer._onSegment(p1, q2, q1)) return true;
        if (o3 === 0 && SatelliteBuildingsLayer._onSegment(p2, p1, q2)) return true;
        if (o4 === 0 && SatelliteBuildingsLayer._onSegment(p2, q1, q2)) return true;
        return false;
    }

    static _intersectsPolygon(a, b) {
        let p = a;
        do {
            if (p.i !== a.i && p.next.i !== a.i && p.i !== b.i && p.next.i !== b.i &&
                SatelliteBuildingsLayer._intersects(p, p.next, a, b)) {
                return true;
            }
            p = p.next;
        } while (p !== a);
        return false;
    }

    static _locallyInside(a, b) {
        return SatelliteBuildingsLayer._area(a.prev, a, a.next) < 0
            ? SatelliteBuildingsLayer._area(a, b, a.next) >= 0 && SatelliteBuildingsLayer._area(a, a.prev, b) >= 0
            : SatelliteBuildingsLayer._area(a, b, a.prev) < 0 || SatelliteBuildingsLayer._area(a, a.next, b) < 0;
    }

    static _middleInside(a, b) {
        let p = a;
        let inside = false;
        const px = (a.x + b.x) / 2;
        const py = (a.y + b.y) / 2;
        do {
            if (((p.y > py) !== (p.next.y > py)) && p.next.y !== p.y &&
                (px < ((p.next.x - p.x) * (py - p.y)) / (p.next.y - p.y) + p.x)) {
                inside = !inside;
            }
            p = p.next;
        } while (p !== a);
        return inside;
    }

    static _splitPolygon(a, b) {
        const a2 = SatelliteBuildingsLayer._createNode(a.i, a.x, a.y);
        const b2 = SatelliteBuildingsLayer._createNode(b.i, b.x, b.y);
        const an = a.next;
        const bp = b.prev;

        a.next = b;
        b.prev = a;

        a2.next = an;
        an.prev = a2;

        b2.next = a2;
        a2.prev = b2;

        bp.next = b2;
        b2.prev = bp;

        return b2;
    }
}
