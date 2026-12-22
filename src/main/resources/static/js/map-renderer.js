class MapRenderer {
     static getCustomMapStyles() {
        return Array.isArray(window.reittiCustomMapStyles)
                ? window.reittiCustomMapStyles
            : [];
    }

    static getMapStyles() {
        return [
            ...MapRenderer.getCustomMapStyles()
        ];
    }

    static _cloneStaticStyleDefinition(definition) {
        if (typeof definition === 'string') {
            return JSON.parse(definition);
        } else {
            return definition;
        }
    }

    static getActiveMapStyleId() {
        const activeStyleId = window.reittiActiveMapStyleId || window.localStorage?.getItem('mapStyleId');
        return MapRenderer.getMapStyles().some(style => style.id === activeStyleId)
            ? activeStyleId
            : MapRenderer.getDefaultMapStyleId();
    }

    static setActiveMapStyleId(mapStyleId) {
        window.reittiActiveMapStyleId = mapStyleId;
        window.localStorage?.setItem('mapStyleId', mapStyleId);
    }

    static getMapStyle(styleId) {
        const styles = MapRenderer.getMapStyles();
        return styles.find(style => style.id === styleId) || styles[0];
    }

    static getDefaultMapStyleId() {
        const styles = MapRenderer.getMapStyles();
        return styles[0]?.id || 'reitti';
    }

    static ensureRTLTextPlugin() {
        if (MapRenderer.rtlTextPluginConfigured || !window.maplibregl?.setRTLTextPlugin) return;

        const pluginUrl = MapRenderer.getMapStyles().find(style => style.rtlTextPluginUrl)?.rtlTextPluginUrl;
        if (!pluginUrl) return;

        try {
            maplibregl.setRTLTextPlugin(pluginUrl, null, true);
        } catch (error) {
            console.warn('Unable to configure RTL text plugin:', error);
        } finally {
            MapRenderer.rtlTextPluginConfigured = true;
        }
    }

    static ensureWorkerUrl() {
        if (!window.maplibregl?.setWorkerUrl) return;
        const contextPath = (window.contextPath || '').replace(/\/$/, '');
        maplibregl.setWorkerUrl(`${window.location.origin}${contextPath}/js/vendor/maplibre-gl-worker.6.16.0.mjs`);
    }

    static getMapStyleValue(mapStyle) {
        if (mapStyle?.mapType === 'vector') {
            if (mapStyle?.styleInputType === 'url') {
                return mapStyle?.styleUrl;
            } else if (mapStyle?.styleInputType === 'json') {
                return MapRenderer._cloneStaticStyleDefinition(mapStyle.styleInput);
            } else {
                throw new Error('Invalid vector style input type');
            }
        } else if (mapStyle?.mapType === 'raster') {
            if (mapStyle?.styleInputType === 'url') {
                return mapStyle?.styleUrl;
            } else {
                throw new Error('Invalid raster style input type');
            }
        } else {
            throw new Error('Invalid map type');
        }
    }

    static get PANORAMAX_SOURCE_ID() { return 'panoramax-coverage'; }
    static get PANORAMAX_SEQUENCES_LAYER_ID() { return 'panoramax-sequences'; }
    static get PANORAMAX_PICTURES_LAYER_ID() { return 'panoramax-pictures'; }
    static get PANORAMAX_GRID_LAYER_ID() { return 'panoramax-grid'; }
    static get PANORAMAX_HIGHLIGHT_SOURCE_ID() { return 'panoramax-highlight'; }
    static get PANORAMAX_HIGHLIGHT_LINE_LAYER_ID() { return 'panoramax-highlight-line'; }
    static get PANORAMAX_HIGHLIGHT_DOT_LAYER_ID() { return 'panoramax-highlight-dot'; }

    static _panoramaxTileUrl() {
        const contextPath = (window.contextPath || '').replace(/\/$/, '');
        return `${window.location.origin}${contextPath}/api/v1/tiles/panoramax/{z}/{x}/{y}.mvt`;
    }

    /**
     * Colors features per sequence: the first hex character of the sequence id
     * selects one of 16 hues, so neighboring sequences get different colors
     * with high probability.
     */
    static _panoramaxSequenceColorExpression(idProperty) {
        const hues = [0, 24, 48, 72, 96, 120, 145, 170, 195, 220, 245, 270, 295, 310, 330, 350];
        const branches = [];
        '0123456789abcdef'.split('').forEach((character, index) => {
            branches.push(character, `hsl(${hues[index]}, 78%, 55%)`);
        });
        return ['match', ['slice', ['to-string', ['get', idProperty]], 0, 1], ...branches, '#FF6F00'];
    }

    constructor(element, userSettings, initialViewState, viewConfig = {}) {
        MapRenderer.ensureWorkerUrl();
        MapRenderer.ensureRTLTextPlugin();
        this.userSettings = userSettings;
        this.transitionQueue = Promise.resolve();
        this.element = document.getElementById(element);
        this.element.classList.add('is-loading');
        this.TERRAIN_PROFILES = {
            // Mapbox/MapTiler standard: (R * 256 * 256 + G * 256 + B) * 0.1 - 10000
            MAPTILER: {
                decoder: { rScaler: 6553.6, gScaler: 25.6, bScaler: 0.1, offset: -10000 },
                scale: 1.5
            },
            // Terrarium: (R * 256 + G + B / 256) - 32768
            TERRARIUM: {
                decoder: { rScaler: 256, gScaler: 1, bScaler: 1 / 256, offset: -32768 },
                scale: 1.5
            }
        };
        const defaultViewConfig = {
            fitConfig: {
                padding: {
                    top: 50,
                    bottom: 100,
                    right: 100,
                    left: 450
                },
                maxZoom: 15,
                duration: 1000,
                essential: true
            }
        }

        this.selectedManager = null;
        this.liveMode = false;
        this._pendingLiveFit = false;
        this.liveFitConfig = {
            padding: { top: 80, right: 80, bottom: 160, left: 80 },
            maxZoom: 16,
            duration: 1000,
            essential: true
        };
        this.viewConfig = {
            ...defaultViewConfig,
            ...viewConfig,
            fitConfig: {
                ...defaultViewConfig.fitConfig,
                ...(viewConfig.fitConfig || {}),
                padding: {
                    ...defaultViewConfig.fitConfig.padding,
                    ...(viewConfig.fitConfig?.padding || {})
                }
            },
            mapDataProviders: viewConfig.mapDataProviders || []
        };
        this.gpsDataManagers = []

        this.viewState = initialViewState;
        this.viewState.mapStyleId = this.viewState.mapStyleId || MapRenderer.getActiveMapStyleId();
        this.currentMapStyle = MapRenderer.getMapStyle(this.viewState.mapStyleId);
        this.satelliteHiddenPaintProperties = new Map();
        this._buildingBaseOpacities = new Map();
        this._enhancedBuildingLayers = new Set();
        this._lastBuildingPitchOpacity = null;
        this.satelliteBuildingsLayer = null;
        this._pitchBearingAllowed = true;
        this.mapEnhancements = window.reittiMapEnhancements || null;
        this._enhancementImageryLayers = new Map();   // datasetId -> {sourceId, layerId}
        this._enhancementTimer = null;
        this._active3dEnhancements = [];
        this._loaded3dEnhancementIds = new Set();
        this._orig3dOriginZ = new WeakMap();
        this._orig3dMaterials = new WeakMap();
        this._tileSkinState = new WeakMap();
        this._tiles3dAerialCache = new Map(); // "url" -> Promise<HTMLImageElement|ImageBitmap|null>
        this._tiles3dSkinVersion = 0;
        this._tiles3dSkinRefreshTimer = null;
        this._tiles3dEntries = new Map(); // datasetId -> { dataset, tileset, ready, fadeProgress, graceTimer }
        this._tiles3dFadeRaf = null;
        this._lastEnhancementMoveSync = 0;
        this._lastTiles3dSignature = '';
        this._lastTiles3dMaterialKey = '';
        this._tiles3dDeckOverlay = null;
        this._tiles3dDeckInterleaved = false;
        this._tiles3dLayers = [];

        const mapOptions = {
            container: element,
            style: MapRenderer.getMapStyleValue(this.currentMapStyle),
            center: [userSettings.homeLongitude, userSettings.homeLatitude],
            pitch: this.viewState.is3d ? 45 : 0,
            maxPitch: 85,
            minZoom: 2,
            attributionControl: false
        };
        if (this.viewState.fixed) {
            mapOptions.interactive = false;
        }
        this.map = new maplibregl.Map(mapOptions);
        this._setupMissingImageResolver();
        // The resolver must be re-applied after each style load: a freshly loaded style creates its
        // own image manager that does not inherit the resolver set before the style existed.
        this.map.on('style.load', () => this._setupMissingImageResolver());

        if (!(this.viewState.fixed || this.viewState.hideAttribution)) {
            this.map.addControl(new maplibregl.AttributionControl(), 'top-right');
        }
        if (this.viewState.showPhotos) {
            this.photosManager = new PhotoClusterManager(this.map, {
                clusterRadius: 80,
                iconSize: 56
            });
        }
        this.avatarMarkers = new Map();
        this.showAvatars = false;
        this.showTransportModes = true;
        this.onPanoramaxFeatureClick = null;
        this.onPanoramaxMapClick = null;
        this._panoramaxHighlightRaf = null;
        this.transitionMarkers = [];
        this._tripTransitionFilter = null;
        this._transitionSignature = null;

        this.terrainLayer = null;
        this.deckOverlay = this._createDeckOverlay(false);
        this.extensionDeckOverlay = null;   // Created on demand; renders extension point layers below buildings
        this.currentTime = 0;

        const defaultDeckParams = {
            trips: {
                trailLength: 700,
                cometWidth: 4,
                cometOpacity: 180,
                shadowWidth: 3,
                shadowOpacity: 155,
                pathWidth: 1.5,
                pathOpacity: 25,
                staticPathWidth: 2.5,
                staticPathOpacity: 200,
                staticPathOpacityWhileAnimating: 30,
                traveledOpacity: 200,
            },
            visits: {
                minZoom: 12,
                polygonMinZoom: 16,
                radius: 1,
                opacity: 66,
                polygonOpacity: 66,
                lineWidth: 1
            },
            bundled: {
                precision: 0.0005,
                weight: 0.5,
                staticPathWidth: 2.5,
                staticPathOpacity: 200,
                pathWidth: 1.5,
                pathOpacity: 40,
                cometWidth: 2,
                cometOpacity: 15,
                shadowWidth: 3,
                shadowOpacity: 30,
            }
        };

        this.deckParams = {
            trips: {
                ...defaultDeckParams.trips,
                ...(this.viewConfig.deckParams?.trips || {})
            },
            visits: {
                ...defaultDeckParams.visits,
                ...(this.viewConfig.deckParams?.visits || {})
            },
            bundled: {
                ...defaultDeckParams.bundled,
                ...(this.viewConfig.deckParams?.bundled || {})
            }
        };
        this.bounds = [];

        this.highlightLayer = null;
        this._initialLoadPromise = this._initializeInitialStyle();

        this._layerInstances = [];           // Current array of core deck.gl layer instances
        this._extensionLayers = new Map();    // Extension geometry layers (paths/polygons) composed into the core deck
        this._extensionPointLayers = new Map(); // Extension point layers rendered in the interleaved deck
        this._extensionPopupOwner = null;
        this._extensionPopupOnClose = null;
        this.extensionPopup = null;
        this._destroyListeners = new Set();
        this._styleChangeListeners = new Set();
        this._terrainChangeListeners = new Set();
        this._layerContextKey = null;         // Structural fingerprint of current layers
        this._terrainExtension = null;        // Cached TerrainExtension instance
        this._cachedVisitPlaces = new Map();  // managerId -> places array (stable ref)
        this._cachedFilteredPolygons = new Map(); // managerId -> filtered places (stable ref)
        this._cachedLayerData = new Map();    // cacheKey -> layerData (per-build cache)
        this._h3AggregationCache = new Map(); // managerId -> Map(targetRes -> aggregatedData)
        this._currentZoom = 0;
        this._prevZoom = 0;
        this._zoomDebounceId = null;
        this._setup();
    }

    /**
     * Registers a transparent 1x1 placeholder for any sprite icon referenced by a style that is
     * missing from the loaded sprite (e.g. OSM POI classes not included in osm-bright). This
     * silences MapLibre's per-tile console warnings without drawing stray placeholder markers.
     */
    _setupMissingImageResolver() {
        if (!this.map || typeof this.map.setMissingStyleImageResolver !== 'function') return;
        const emptyPixel = new Uint8ClampedArray(4);
        try {
            this.map.setMissingStyleImageResolver(id => {
                if (!this.map || this.map.hasImage?.(id)) return;
                try {
                    this.map.addImage(id, { width: 1, height: 1, data: emptyPixel });
                } catch (_) {
                    // ignore duplicate or unavailable image registrations
                }
            });
        } catch (_) {
            // never interrupt map initialization
        }
    }

    _getTargetH3Resolution(zoom) {
        if (zoom < 5) return 2;
        if (zoom < 7) return 3;
        if (zoom < 8) return 4;
        if (zoom < 9) return 5;
        if (zoom < 10) return 6;
        if (zoom < 11) return 8;
        if (zoom < 13) return 9;
        if (zoom < 14) return 10;
        if (zoom < 15) return 11;
        return 12;
    }

    _getAggregatedH3Cells(manager) {
        const targetRes = this._getTargetH3Resolution(this._currentZoom);

        if (!this._h3AggregationCache.has(manager.id)) {
            this._h3AggregationCache.set(manager.id, new Map());
        }
        const managerCache = this._h3AggregationCache.get(manager.id);

        // Return cached data if we already aggregated for this resolution
        if (managerCache.has(targetRes)) {
            return managerCache.get(targetRes);
        }

        // Clear old resolutions for this manager to save memory
        managerCache.clear();

        const aggregated = new Map();
        manager.h3Cells.forEach((buckets, hexStr) => {
            const bigIntVal = BigInt('0x' + hexStr);
            const lower = Number(bigIntVal & 0xFFFFFFFFn);
            const upper = Number((bigIntVal >> 32n) & 0xFFFFFFFFn);
            const h3Index = h3.splitLongToH3Index(lower, upper);

            const parentIndex = h3.cellToParent(h3Index, targetRes);

            if (!aggregated.has(parentIndex)) {
                aggregated.set(parentIndex, new Map()); // Map of time -> count
            }
            const timeMap = aggregated.get(parentIndex);

            buckets.forEach(b => {
                timeMap.set(b.time, (timeMap.get(b.time) || 0) + b.count);
            });
        });

        const finalAggregated = new Map();
        aggregated.forEach((timeMap, parentIndex) => {
            const sortedBuckets = Array.from(timeMap.entries())
                .map((k) => ({time: k[0], count: k[1]}))
                .sort((a, b) => new Date(a.time) - new Date(b.time));
            finalAggregated.set(parentIndex, sortedBuckets);
        });

        managerCache.set(targetRes, finalAggregated);
        return finalAggregated;
    }

    /**
     * Returns a FRESH extensions array each call, but reuses the
     * same TerrainExtension instance. deck.gl diffs extensions by
     * the extension OBJECT identity, not the array reference, so
     * this avoids re-initialization while preventing array mutation
     * conflicts between layers.
     */
    _getTerrainExtensions() {
        if (this.viewState.renderTerrain) {
            if (!this._terrainExtension) {
                this._terrainExtension = new deck._TerrainExtension({
                    elevationLayerId: 'terrain-loader'
                });
            }
            // New array each call — deck.gl mutates the array during init
            return [this._terrainExtension];
        }
        return [];
    }

    /**
     * PathLayer has no getTimestamps accessor. When the data object
     * from getLayerData() contains getTimestamps in attributes,
     * deck.gl asserts that every attribute maps to a known accessor.
     *
     * This creates a lightweight wrapper that only exposes getPath.
     * The inner Float32Array buffer retains the SAME reference, so
     * deck.gl will not re-upload to GPU despite the new wrapper object.
     *
     * Only called during structural rebuilds (_buildLayers), not during
     * animation updates (_updateAnimatedLayers), so the wrapper overhead
     * is negligible.
     */
    _stripForPathLayer(layerData) {
        if (!layerData || !layerData.attributes) return layerData;
        return {
            length: layerData.length,
            startIndices: layerData.startIndices,
            attributes: {
                getPath: layerData.attributes.getPath
            }
        };
    }

    /**
     * Returns a string that captures every structural input to the layer tree.
     * If this string hasn't changed, we skip the full rebuild and only
     * update animation/zoom-dependent props.
     */
    _getLayerContextKey() {
        const managers = this.gpsDataManagers
            .filter(m => this.selectedManager == null || m.id === this.selectedManager)
            .map(m => `${m.id}:${m.cursor}:${m.cleanedCursor}:${m.snappedVersion}:${m.loadingState}:${m.visits?.length || 0}:${m.modeSegments?.length || 0}`)
            .join('|');

        return JSON.stringify({
            managers,
            viewMode: this.viewState.viewMode,
            aggregated: this.viewState.aggregated,
            renderTerrain: this.viewState.renderTerrain,
            animating: this.viewState.animating,
            selectedManager: this.selectedManager,
            showTransportModes: this.showTransportModes,
            highlight: this.highlightLayer ? '1' : '0',
        });
    }

    /**
     * Within a single _buildLayers call, getLayerData is called multiple
     * times with identical arguments (once per layer type). Cache the
     * result per-build so we only call the manager once.
     */
    _getCachedLayerData(manager, mode, isAggregate) {
        const key = `${manager.id}:${mode}:${isAggregate}`;
        if (this._cachedLayerData.has(key)) {
            return this._cachedLayerData.get(key);
        }
        const data = manager.getLayerData(mode, isAggregate);
        this._cachedLayerData.set(key, data);
        return data;
    }

    /**
     * Returns STABLE references for visit data arrays.
     * `places.filter(...)` creates a new array each call, which forces
     * deck.gl to re-upload. We cache until visits change.
     */
    _getCachedVisitPlaces(manager) {
        const version = `${manager.id}:${manager.visits?.length || 0}:${manager.snappedVersion}`;
        if (this._cachedVisitPlaces.has(version)) {
            return this._cachedVisitPlaces.get(version);
        }
        // Clear old entries for this manager
        for (const key of this._cachedVisitPlaces.keys()) {
            if (key.startsWith(`${manager.id}:`)) {
                this._cachedVisitPlaces.delete(key);
            }
        }
        const places = manager.visits || [];
        const filteredPolygons = places.filter(p => p.polygon);
        this._cachedVisitPlaces.set(version, {places, filteredPolygons});
        return {places, filteredPolygons};
    }

    /**
     * Full layer rebuild. Called only when structural inputs change
     * (data loaded, viewMode/aggregated/terrain/animating toggled, manager set changed).
     *
     * If nothing structural changed since last call, delegates to
     * _updateAnimatedLayers() for a lightweight currentTime-only update.
     */
    _buildLayers() {
        const contextKey = this._getLayerContextKey();
        const keyChanged = contextKey !== this._layerContextKey;

        if (!keyChanged && this._layerInstances.length > 0) {
            this._updateAnimatedLayers();
            return;
        }

        if (this.viewState.viewMode === 'H3') {
            const allLayers = [];
            this.gpsDataManagers.forEach(manager => {
                if (manager.h3Cells && manager.h3Cells.size > 0) {
                    const aggregatedCells = this._getAggregatedH3Cells(manager);
                    const hexagons = Array.from(aggregatedCells.keys());
                    allLayers.push(new deck.H3HexagonLayer({
                        id: `h3-hexagon-${manager.id}`,
                        data: hexagons,
                        getHexagon: hex => hex,
                        extruded: false,
                        getFillColor: hex => {
                            const buckets = aggregatedCells.get(hex);
                            let cumulative = 0;

                            if (!this.viewState.animating) {
                                cumulative = buckets.reduce((sum, b) => sum + b.count, 0);
                            } else {
                                for (const bucket of buckets) {
                                    const bucketTime = new Date(bucket.time).getTime() / 1000;
                                    if (bucketTime <= this.viewState.currentTime) {
                                        cumulative += bucket.count;
                                    } else {
                                        break;
                                    }
                                }
                            }

                            const alpha = Math.min(255, cumulative * 2.5);
                            return [...manager.color, alpha];
                        },
                        stroked: true,
                        getLineColor: [...manager.color, 255],
                        getLineWidth: 1.5,
                        lineWidthMinPixels: 0.5,
                        pickable: true,
                        coverage: 0.90,
                        opacity: 0.9,
                        updateTriggers: {
                            getFillColor: [this.viewState.animating, this.viewState.currentTime, manager.cursor]
                        }
                    }));
                }
            });
            this._layerInstances = allLayers;
            this.deckOverlay.setProps({ layers: this._composeWithExtensionLayers(allLayers) });
            this._clearTransitionMarkers();
            return;
        }

        this._layerContextKey = contextKey;
        this._cachedLayerData.clear();

        const allLayers = [];

        if (this.viewState.renderTerrain && this.terrainLayer) {
            allLayers.push(this.terrainLayer);
        }

        // The TerrainExtension must be present from the first build: deck.gl only
        // calls an extension's initializeState when a layer is first created, and
        // that is what registers the TerrainEffect. Gating the extension on tile
        // readiness leaves the effect unregistered and the layers invisible.
        const extensions = this._getTerrainExtensions();
        const terrainDrawMode = this.viewState.renderTerrain ? 'offset' : undefined;

        this.gpsDataManagers.forEach(manager => {
            if (this.selectedManager != null && manager.id !== this.selectedManager) return;

            const layerKey = `${manager.id}-${this.viewState.aggregated ? 'agg' : 'lin'}-${this.viewState.renderTerrain ? 'terrain' : 'flat'}`;
            const totalTimeSpanSec = this.viewState.aggregated ? 24 * 60 * 60 : (manager.maxTimestamp - manager.minTimestamp);
            const calculatedTrail = Math.max(1800, totalTimeSpanSec * 0.02);

            if (manager.cursor > 0) {
                if (this.viewState.viewMode === 'BUNDLED') {
                    allLayers.push(...this._buildBundleLayers(layerKey, manager, extensions, terrainDrawMode, calculatedTrail));
                } else {
                    const isSmoothed = this.viewState.viewMode === 'SMOOTHED';
                    const buffer = this.viewState.viewMode === 'RAW' ? 'raw' : isSmoothed ? 'smoothed' : 'cleaned';
                    const cursor = this.viewState.viewMode === 'LINEAR' ? manager.cleanedCursor : isSmoothed ? manager.smoothedCursor : manager.cursor;
                    const layerData = this._getCachedLayerData(manager, buffer, this.viewState.aggregated);

                    const strippedData = this._stripForPathLayer(layerData);

                    const segmentPaths = this.showTransportModes ? manager.getSegmentPaths(isSmoothed) : null;
                    if (segmentPaths && segmentPaths.length > 0) {
                        try {
                            allLayers.push(new deck.PathLayer({
                                id: `paths-static-colored-${layerKey}`,
                                data: segmentPaths,
                                getPath: d => d.path,
                                getColor: d => {
                                    const c = this._hexToRgbArray(d.color) || manager.color;
                                    const alpha = this.viewState.animating
                                        ? this.deckParams.trips.staticPathOpacityWhileAnimating
                                        : this.deckParams.trips.staticPathOpacity;
                                    return [...c, alpha];
                                },
                                getWidth: this.deckParams.trips.staticPathWidth,
                                widthMinPixels: this.deckParams.trips.staticPathWidth,
                                visible: true,
                                capRounded: true,
                                jointRounded: true,
                                extensions: extensions,
                                ...(terrainDrawMode && { terrainDrawMode }),
                                parameters: {
                                    depthTest: true,
                                    polygonOffsetFill: true
                                },
                                updateTriggers: {
                                    getColor: [manager.color, this.showTransportModes, this.viewState.animating],
                                }
                            }));
                        } catch (e) {
                            console.error('%c[_buildLayers] colored PathLayer creation FAILED', 'color: #ff0000; font-weight: bold', e);
                        }
                    } else {
                        try {
                            allLayers.push(new deck.PathLayer({
                                id: `paths-static-fixed-${layerKey}`,
                                data: strippedData,
                                positionFormat: 'XYZ',
                                getColor: [...manager.color, this.viewState.animating
                                    ? this.deckParams.trips.staticPathOpacityWhileAnimating
                                    : this.deckParams.trips.staticPathOpacity],
                                getWidth: this.deckParams.trips.staticPathWidth,
                                widthMinPixels: this.deckParams.trips.staticPathWidth,
                                visible: true,
                                capRounded: true,
                                jointRounded: true,
                                extensions: extensions,
                                ...(terrainDrawMode && { terrainDrawMode }),
                                parameters: {
                                    depthTest: true,
                                    polygonOffsetFill: true
                                },
                                updateTriggers: {
                                    data: [manager.buffer?.length, buffer],
                                    getPath: [cursor, buffer, this.viewState.renderTerrain],
                                    getColor: [manager.color, this.viewState.animating],
                                }
                            }));
                        } catch (e) {
                            console.error('%c[_buildLayers] PathLayer creation FAILED', 'color: #ff0000; font-weight: bold');
                            console.error('  layerKey:', layerKey);
                            console.error('  error:', e);
                            console.error('  strippedData:', strippedData);
                            throw e;
                        }
                    }

                    if (this.viewState.animating) {
                        // TRAVELED GROUND: never-fading trail that paints the
                        // already-traveled past at the default static path alpha
                        allLayers.push(new deck.TripsLayer({
                            id: `trips-traveled-${layerKey}`,
                            data: layerData,
                            positionFormat: 'XYZ',
                            getColor: manager.color,
                            opacity: this.deckParams.trips.traveledOpacity,
                            widthMinPixels: this.deckParams.trips.staticPathWidth,
                            trailLength: 999999999,
                            visible: this.viewState.animating,
                            currentTime: this.viewState.currentTime,
                            capRounded: true,
                            jointRounded: true,
                            parameters: { depthTest: false },
                            extensions: extensions,
                            ...(terrainDrawMode && { terrainDrawMode }),
                            updateTriggers: {
                                data: [manager.buffer?.length, buffer],
                                getPath: [cursor, buffer, this.viewState.renderTerrain],
                                getTimestamps: [this.viewState.aggregated],
                            }
                        }));

                        allLayers.push(new deck.TripsLayer({
                            id: `trips-shadow-${layerKey}`,
                            data: layerData,
                            positionFormat: 'XYZ',
                            getColor: manager.color,
                            opacity: this.deckParams.trips.shadowOpacity,
                            widthMinPixels: this.deckParams.trips.shadowWidth,
                            trailLength: calculatedTrail,
                            visible: this.viewState.animating,
                            currentTime: this.viewState.currentTime,
                            capRounded: true,
                            jointRounded: true,
                            parameters: { depthTest: false },
                            extensions: extensions,
                            ...(terrainDrawMode && { terrainDrawMode }),
                            updateTriggers: {
                                data: [manager.buffer?.length, buffer],
                                getPath: [cursor, buffer, this.viewState.renderTerrain],
                                getTimestamps: [this.viewState.aggregated],
                            }
                        }));

                        allLayers.push(new deck.TripsLayer({
                            id: `trips-core-${layerKey}`,
                            data: layerData,
                            positionFormat: 'XYZ',
                            getColor: [255, 255, 255, 100],
                            opacity: this.deckParams.trips.cometOpacity * this.viewState.animating,
                            widthMinPixels: this.deckParams.trips.cometWidth,
                            trailLength: calculatedTrail * 1.2,
                            currentTime: this.viewState.currentTime,
                            capRounded: true,
                            jointRounded: true,
                            extensions: extensions,
                            ...(terrainDrawMode && { terrainDrawMode }),
                            updateTriggers: {
                                data: [manager.buffer?.length, buffer],
                                getPath: [cursor, buffer, this.viewState.renderTerrain],
                                currentTime: [this.viewState.currentTime],
                                getTimestamps: [this.viewState.aggregated],
                            }
                        }));
                        allLayers.push(this._buildCurrentPositionHaloLayer(manager));
                        allLayers.push(this._buildCurrentPositionLayer(manager));

                    }
                }
            }

            allLayers.push(...this._buildVisitLayers(layerKey, manager, extensions, terrainDrawMode));


        });

        if (this.highlightLayer) {
            allLayers.push(this.highlightLayer);
        }

        this._layerInstances = allLayers;
        this.deckOverlay.setProps({ layers: this._composeWithExtensionLayers(allLayers) });

        if (this.map && typeof this.map.triggerRepaint === 'function') {
            this.map.resize();
        }

        this._syncTransitionMarkers();
    }

    _updateAnimatedLayers() {
        if (this._layerInstances.length === 0) {
            return;
        }

        const isOverview = !this.viewState.animating;
        const currentTime = this.viewState.currentTime;
        const zoom = this._currentZoom;

        let reused = 0, cloned = 0, recreated = 0;

        const updated = this._layerInstances.map(layer => {
            const id = layer.props.id;

            if (id.includes('paths-static-fixed') ||
                id.includes('paths-static-colored') ||
                id.includes('bundled-paths-static') ||
                id === 'highlight-segment' ||
                id === 'terrain-loader') {
                reused++;
                return layer;
            }

            if (layer instanceof deck.TripsLayer) {
                cloned++;
                return layer.clone({ currentTime: this.viewState.currentTime });
            }

            if (id.startsWith('current-position-halo-')) {
                const managerId = id.replace('current-position-halo-', '');
                const manager = this.gpsDataManagers.find(m => m.id === managerId);
                if (manager) {
                    return this._buildCurrentPositionHaloLayer(manager);
                }
            }

            if (id.startsWith('current-position-')) {
                const managerId = id.replace('current-position-', '');
                const manager = this.gpsDataManagers.find(m => m.id === managerId);
                if (manager) {
                    return this._buildCurrentPositionLayer(manager);
                }
            }

            if (id.startsWith('visit-') || id.startsWith('place-')) {
                recreated++;
                const manager = this.gpsDataManagers.find(m => id.includes(`${m.id}-`));
                if (manager) {
                    const extensions = this._getTerrainExtensions();
                    const terrainDrawMode = this.viewState.renderTerrain ? 'offset' : undefined;
                    return this._recreateVisitLayer(id, manager, extensions, terrainDrawMode, isOverview, currentTime, zoom);
                }
            }

            return layer;
        });

        this._layerInstances = updated;
        this.deckOverlay.setProps({ layers: this._composeWithExtensionLayers(updated) });
    }

    _recreateVisitLayer(id, manager, extensions, terrainDrawMode, isOverview, currentTime, zoom) {
        const {places, filteredPolygons} = this._getCachedVisitPlaces(manager);
        const color = manager.color;
        const dp = this.deckParams.visits;

        if (id.startsWith('visit-polygons')) {
            const layerKey = id.replace('visit-polygons-', '');
            return new deck.PolygonLayer({
                id: id,
                data: filteredPolygons, // STABLE ref from cache
                getPolygon: d => {
                    if (!d.polygon || !Array.isArray(d.polygon)) return [];
                    return d.polygon.map(point => [point.longitude, point.latitude]);
                },
                getFillColor: d => [...color, dp.polygonOpacity],
                getLineColor: d => [...color, 255],
                pickable: true,
                depthTest: true,
                onHover: info => this._updateTooltip(info),
                visible: isOverview && zoom > dp.polygonMinZoom,
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getFillColor: [currentTime],
                    visible: [isOverview, zoom],
                    data: manager.visits?.length
                }
            });
        }

        if (id.startsWith('place-outer-circles')) {
            return new deck.ScatterplotLayer({
                id: id,
                data: places, // STABLE ref from cache
                getPosition: d => d.coordinates,
                getRadius: d => {
                    if (isOverview && zoom > dp.polygonMinZoom && d.polygon) return 0;
                    const duration = isOverview
                        ? (d.totalDurationSec || 0)
                        : this._getActiveVisitEffect(d).seconds;
                    if (duration <= 0) return 0;
                    const minRadius = isOverview ? dp.radius : (dp.radius * 1.5);
                    const maxRadius = isOverview ? 100 : 150;
                    const scalingFactor = isOverview ? 0.8 : 1.2;
                    const calculated = minRadius + (Math.sqrt(duration) * scalingFactor);
                    return Math.min(calculated, maxRadius);
                },
                getFillColor: d => [...color, isOverview ? dp.opacity : (this._getActiveVisitEffect(d).opacity * dp.opacity)],
                getLineColor: d => [...color, 255],
                stroked: true,
                getLineWidth: dp.lineWidth,
                pickable: true,
                depthTest: true,
                onHover: info => this._updateTooltip(info),
                visible: !isOverview || (isOverview && zoom > dp.minZoom),
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getRadius: [currentTime, isOverview, zoom],
                    getFillColor: [currentTime, isOverview],
                    data: manager.visits?.length
                },
                transitions: {
                    getRadius: {
                        type: 'spring',
                        stiffness: 0.1,
                        damping: 0.15,
                        enter: d => [0]
                    }
                }
            });
        }

        if (id.startsWith('place-inner-circles')) {
            return new deck.ScatterplotLayer({
                id: id,
                data: places, // STABLE ref from cache
                getPosition: d => d.coordinates,
                getRadius: d => {
                    if (isOverview && zoom > dp.polygonMinZoom && d.polygon) return 0;
                    return 8;
                },
                stroked: true,
                lineWidthMinPixels: dp.lineWidth,
                depthTest: false,
                getLineColor: d => {
                    const isActive = d.activeRanges.some(r => currentTime >= r.start && currentTime <= r.end);
                    const alpha = (isOverview || isActive) ? 255 : 0;
                    return [0, 0, 0, alpha];
                },
                getFillColor: d => {
                    const isActive = d.activeRanges.some(r => currentTime >= r.start && currentTime <= r.end);
                    const alpha = (isOverview || isActive) ? 255 : 0;
                    return [255, 255, 255, alpha];
                },
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getRadius: [currentTime, isOverview, zoom],
                    getFillColor: [currentTime, isOverview],
                    getLineColor: [currentTime, isOverview],
                    data: manager.visits?.length
                },
                pickable: true,
                onHover: info => this._updateTooltip(info),
            });
        }

        // Fallback: return original
        return this._layerInstances.find(l => l.props.id === id);
    }
    async _initializeInitialStyle() {
        let loaded = await this._waitForStyleLoad(this.currentMapStyle);
        if (!loaded) {
            loaded = await this._fallbackToDefaultStyle();
        }

        if (!loaded) {
            this.element.classList.remove('is-loading');
            console.warn('Map style failed to load and no fallback style was available.');
            return;
        }

        this._ensureStyleCompatibilityLayers();
        await this._switchTerrainLayer(this.viewState.renderTerrain);
        this._applySatellitePaintProperties(this.viewState.renderSatelliteView);
        this._switchMapBuildingLayer();
        if (this.mapEnhancements) {
            this._scheduleEnhancementSync(0);
        }
        this._switchPanoramaxLayer(this.viewState.renderPanoramax === true);
        await this._switchProjection(this.viewState.renderGlobe);
        this._syncPitchBearingState(false);
        this.element.classList.remove('is-loading');
        this.element.classList.add('is-loaded');
        console.log('Map style loaded successfully.');
    }

    async updateViewState(next) {
        this.transitionQueue = this.transitionQueue
            .catch(error => {
                console.error('Previous map state transition failed:', error);
            })
            .then(() => this._updateViewStateInternal(next))
            .catch(error => {
                console.error('Map state transition failed:', error);
            });
        return this.transitionQueue;
    }

    async _updateViewStateInternal(next) {
        await this._initialLoadPromise;
        const prev = { ...this.viewState };
        this.viewState = next;

        const styleChanged = prev.mapStyleId !== next.mapStyleId;
        const projectionChanged = prev.renderGlobe !== next.renderGlobe;
        const satelliteChanged  = prev.renderSatelliteView !== next.renderSatelliteView;
        const satelliteRoofsChanged = prev.renderSatelliteRoofs !== next.renderSatelliteRoofs;
        const panoramaxChanged  = prev.renderPanoramax !== next.renderPanoramax;
        const terrainChanged    = prev.renderTerrain !== next.renderTerrain;
        const buildingsChanged  = (prev.renderBuildings !== next.renderBuildings) || (prev.is3d !== next.is3d);

        if (styleChanged) {
            const styleSwitched = await this._switchMapStyle(next.mapStyleId);
            if (!styleSwitched) {
                this.viewState = {
                    ...next,
                    mapStyleId: prev.mapStyleId
                };
            }
            this._ensureStyleCompatibilityLayers();
            await this._switchTerrainLayer(this.viewState.renderTerrain);
            this._applySatellitePaintProperties(this.viewState.renderSatelliteView);
            this._switchMapBuildingLayer();
            if (this.mapEnhancements) {
                this._scheduleEnhancementSync(0);
            }
            this._switchPanoramaxLayer(this.viewState.renderPanoramax === true);
            await this._switchProjection(this.viewState.renderGlobe);
            this._syncPitchBearingState(false);
            this._rerenderOverlays();
            return;
        }

        // 1) If projection or satellite changes, temporarily turn off terrain to avoid render bugs.
        if (projectionChanged || satelliteChanged) {
            const terrainWasOn = !!this.map.getTerrain();

            if (terrainWasOn) {
                await this._switchTerrainLayer(false);
            }

            if (projectionChanged) {
                await this._switchProjection(next.renderGlobe);
            }

            if (satelliteChanged) {
                await this._switchSatelliteLayer(next.renderSatelliteView); // paint-only
            }

            if (panoramaxChanged) {
                this._switchPanoramaxLayer(next.renderPanoramax === true);
            }

            // Re-enable terrain if final desired state is on
            if (next.renderTerrain) {
                await this._switchTerrainLayer(true);
            }

            // Buildings can be applied after style/projection/satellite are stable
            if (buildingsChanged || satelliteRoofsChanged) {
                this._switchMapBuildingLayer(next.renderBuildings && next.is3d);
            }

            // Sync pitch/bearing after geometry changes
            this._syncPitchBearingState();
            this._rerenderOverlays();
            return;
        }

        // 2) Else, toggle terrain alone if changed
        if (terrainChanged) {
            await this._switchTerrainLayer(next.renderTerrain);
        }

        // 2b) Panoramax coverage is a pure visibility toggle
        if (panoramaxChanged) {
            this._switchPanoramaxLayer(next.renderPanoramax === true);
        }

        // 3) Buildings or satellite roofs if changed
        if (buildingsChanged) {
            this._switchMapBuildingLayer(next.renderBuildings && next.is3d);
        } else if (satelliteRoofsChanged) {
            this._syncSatelliteBuildingsLayer();
            this._updateBuildingOpacityForPitch(true);
            if (this.mapEnhancements) this._syncEnhancementBuildings3d();
        }

        // 4) Sync input constraints and refresh overlays
        this._syncPitchBearingState();
        this._rerenderOverlays();
    }

    _createDeckOverlay(interleaved = false) {
        // Core layers render overlaid, above the map canvas, so the terrain mesh
        // cannot clip the trip paths. Extension layers render interleaved so they
        // can be inserted below buildings; fall back to overlaid when the running
        // map/WebGL setup does not support interleaving.
        const modes = interleaved ? [true, false] : [false];
        for (const mode of modes) {
            try {
                const overlay = new deck.MapLibreOverlay({
                    interleaved: mode,
                    layers: []
                });
                this.map.addControl(overlay);
                if (interleaved) {
                    this._extensionDeckInterleaved = mode;
                } else {
                    this._deckInterleaved = mode;
                }
                return overlay;
            } catch (error) {
                console.warn(
                    interleaved && mode
                        ? 'Interleaved deck.gl overlay is unavailable; extension placement below buildings will be ignored.'
                        : 'Unable to create the deck.gl overlay.',
                    error
                );
            }
        }
        throw new Error('Unable to create the deck.gl overlay');
    }

    getExtensionTerrainExtension() {
        return this.viewState.renderTerrain ? this._getTerrainExtensions()[0] : null;
    }

    getExtensionElevation(longitude, latitude) {
        if (!this.viewState.renderTerrain || typeof this.map?.queryTerrainElevation !== 'function') return null;
        try {
            return this.map.queryTerrainElevation([longitude, latitude]);
        } catch (error) {
            return null;
        }
    }

    _getBuildingLayerIds() {
        const layers = this.map?.getStyle?.()?.layers || [];
        return layers
            .filter(layer => layer.type === 'fill-extrusion')
            .filter(layer => {
                const id = String(layer.id || '').toLowerCase();
                const sourceLayer = String(layer['source-layer'] || '').toLowerCase();
                return id.includes('building') || sourceLayer.includes('building');
            })
            .map(layer => layer.id)
            .filter(layerId => this.map.getLayer(layerId));
    }

    _ensureExtensionDeckOverlay() {
        if (!this.extensionDeckOverlay) {
            this.extensionDeckOverlay = this._createDeckOverlay(true);
        }
        return this.extensionDeckOverlay;
    }

    getExtensionBeforeId(placement) {
        if (!this.map?.getStyle) return undefined;
        this._ensureExtensionDeckOverlay();
        if (!this._extensionDeckInterleaved) return undefined;
        if (placement === 'behind-buildings') {
            const buildingIds = this._getBuildingLayerIds();
            return buildingIds[0] || this._getFirstSymbolLayerId();
        }
        if (placement === 'above-buildings') {
            const buildingIds = this._getBuildingLayerIds();
            const styleLayers = this.map.getStyle()?.layers || [];
            const lastBuildingId = buildingIds.at(-1);
            if (lastBuildingId) {
                const index = styleLayers.findIndex(layer => layer.id === lastBuildingId);
                const nextLayer = styleLayers.slice(index + 1).find(layer => this.map.getLayer(layer.id));
                return nextLayer?.id;
            }
            return this._getFirstSymbolLayerId();
        }
        return undefined;
    }

    _extensionPlacementRank(placement) {
        return MapRenderer.EXTENSION_PLACEMENT_RANKS[placement] ?? MapRenderer.EXTENSION_PLACEMENT_RANKS.top;
    }

    _getStyleCapabilities() {
        return this.currentMapStyle?.capabilities || {};
    }

    _cloneStyleDefinition(definition) {
        return JSON.parse(JSON.stringify(definition));
    }

    _getFirstSymbolLayerId() {
        const layers = this.map.getStyle()?.layers || [];
        return layers.find(layer => layer.type === 'symbol')?.id;
    }

    _ensureSource(sourceId, sourceDefinition) {
        if (!sourceId || !sourceDefinition || this.map.getSource(sourceId)) return;
        this.map.addSource(sourceId, this._cloneStyleDefinition(sourceDefinition));
    }

    _ensureLayer(layerDefinition, beforeLayerId = this._getFirstSymbolLayerId()) {
        if (!layerDefinition || this.map.getLayer(layerDefinition.id)) return;

        const layer = this._cloneStyleDefinition(layerDefinition);
        const sourceId = layer.source;
        if (sourceId && !this.map.getSource(sourceId)) {
            console.warn(`Cannot add map layer ${layer.id}; source ${sourceId} is not available.`);
            return;
        }

        if (beforeLayerId && this.map.getLayer(beforeLayerId)) {
            this.map.addLayer(layer, beforeLayerId);
        } else {
            this.map.addLayer(layer);
        }
    }

    _ensureStyleCompatibilityLayers() {
        const capabilities = this._getStyleCapabilities();
        const buildingLayerDefinitions = capabilities.building3dLayerDefinitions || [];
        const needsBuildingSource = buildingLayerDefinitions.some(layerDefinition => layerDefinition.source === capabilities.buildingSourceId);

        this._ensureSource(capabilities.terrainSourceId, capabilities.terrainSourceDefinition);
        this._ensureSource(capabilities.satelliteSourceId, capabilities.satelliteSourceDefinition);
        if (needsBuildingSource) {
            this._ensureSource(capabilities.buildingSourceId, capabilities.buildingSourceDefinition);
        }

        this._ensureLayer(capabilities.satelliteLayerDefinition);
        this._ensureLayer(capabilities.hillshadeLayerDefinition);
        buildingLayerDefinitions.forEach(layerDefinition => this._ensureLayer(layerDefinition));
        this._ensurePanoramaxLayers();
    }

    _ensurePanoramaxLayers() {
        this._ensureSource(MapRenderer.PANORAMAX_SOURCE_ID, this._panoramaxSourceDefinition());
        this._ensureSource(MapRenderer.PANORAMAX_HIGHLIGHT_SOURCE_ID, {
            type: 'geojson',
            data: { type: 'FeatureCollection', features: [] }
        });
        const definitions = this._panoramaxLayerDefinitions();
        this._ensureLayer(definitions.sequences);
        this._ensureLayer(definitions.pictures);
        this._ensureLayer(definitions.grid);
        this._ensureLayer(definitions.highlightLine);
        this._ensureLayer(definitions.highlightDot);
    }

    _panoramaxSourceDefinition() {
        return {
            type: 'vector',
            tiles: [MapRenderer._panoramaxTileUrl()],
            minzoom: 0,
            maxzoom: 15,
            attribution: '<a href="https://panoramax.fr" target="_blank">&copy; Panoramax</a>'
        };
    }

    _panoramaxLayerDefinitions() {
        const sourceId = MapRenderer.PANORAMAX_SOURCE_ID;
        // Only equirectangular (360°) imagery is shown and clickable; the
        // tiles carry the capture type on both layers.
        const type360Filter = ['==', ['get', 'type'], 'equirectangular'];
        return {
            sequences: {
                id: MapRenderer.PANORAMAX_SEQUENCES_LAYER_ID,
                type: 'line',
                source: sourceId,
                'source-layer': 'sequences',
                filter: type360Filter,
                layout: {
                    'line-cap': 'square',
                    visibility: 'none'
                },
                paint: {
                    'line-color': MapRenderer._panoramaxSequenceColorExpression('id'),
                    'line-width': ['interpolate', ['linear'], ['zoom'], 0, 0.5, 10, 2, 14, 4, 16, 5, 22, 3],
                    'line-opacity': ['interpolate', ['linear'], ['zoom'], 6.25, 0, 7, 1]
                }
            },
            pictures: {
                id: MapRenderer.PANORAMAX_PICTURES_LAYER_ID,
                type: 'circle',
                source: sourceId,
                'source-layer': 'pictures',
                filter: type360Filter,
                layout: {
                    visibility: 'none'
                },
                paint: {
                    'circle-color': MapRenderer._panoramaxSequenceColorExpression('first_sequence'),
                    'circle-opacity': ['interpolate', ['linear'], ['zoom'], 15, 0, 16, 1],
                    'circle-radius': ['interpolate', ['linear'], ['zoom'], 15, 4.5, 17, 8, 22, 12],
                    'circle-stroke-color': '#ffffff',
                    'circle-stroke-width': ['interpolate', ['linear'], ['zoom'], 17, 0, 20, 2]
                }
            },
            grid: {
                id: MapRenderer.PANORAMAX_GRID_LAYER_ID,
                type: 'circle',
                source: sourceId,
                'source-layer': 'grid',
                // Only show overview blobs that actually contain 360° content,
                // so the zoomed-out map predicts where colored lines will
                // appear when zooming in (matches the 360°-only lines/dots).
                filter: ['>', ['to-number', ['get', 'nb_360_pictures']], 0],
                layout: {
                    visibility: 'none',
                    'circle-sort-key': ['get', 'coef']
                },
                paint: {
                    'circle-radius': ['interpolate', ['linear'], ['zoom'],
                        1, ['match', ['get', 'coef'], 0, 0, 1],
                        4, ['match', ['get', 'coef'], 0, 0, 6],
                        5, ['match', ['get', 'coef'], 0, 0, 2.5],
                        6, ['match', ['get', 'coef'], 0, 0, 4],
                        7, ['match', ['get', 'coef'], 0, 0, 7]],
                    'circle-color': ['interpolate', ['linear'], ['get', 'coef'], 0, '#FFA726', 0.5, '#E65100', 1, '#3E2723'],
                    'circle-opacity': ['interpolate', ['linear'], ['zoom'], 4, 0.5, 5, 1, 6.75, 1, 7, 0]
                }
            },
            highlightLine: {
                id: MapRenderer.PANORAMAX_HIGHLIGHT_LINE_LAYER_ID,
                type: 'line',
                source: MapRenderer.PANORAMAX_HIGHLIGHT_SOURCE_ID,
                filter: ['==', ['geometry-type'], 'LineString'],
                layout: {
                    visibility: 'none'
                },
                paint: {
                    'line-color': '#FFFFFF',
                    'line-width': ['interpolate', ['linear'], ['zoom'], 10, 4, 14, 7, 18, 10],
                    'line-opacity': 0.9
                }
            },
            highlightDot: {
                id: MapRenderer.PANORAMAX_HIGHLIGHT_DOT_LAYER_ID,
                type: 'circle',
                source: MapRenderer.PANORAMAX_HIGHLIGHT_SOURCE_ID,
                filter: ['==', ['geometry-type'], 'Point'],
                layout: {
                    visibility: 'none'
                },
                paint: {
                    'circle-radius': ['interpolate', ['linear'], ['zoom'], 15, 7, 20, 14],
                    'circle-color': '#FFFFFF',
                    'circle-opacity': 0.95,
                    'circle-stroke-color': '#FF6F00',
                    'circle-stroke-width': 3
                }
            }
        };
    }

    _switchPanoramaxLayer(enable) {
        const definitions = this._panoramaxLayerDefinitions();
        [definitions.sequences, definitions.pictures, definitions.grid, definitions.highlightLine, definitions.highlightDot].forEach(definition => {
            if (this.map.getLayer(definition.id)) {
                this.map.setLayoutProperty(definition.id, 'visibility', enable ? 'visible' : 'none');
            }
        });
    }

    async _waitForStyleLoad(mapStyle, timeoutMs = 10000) {
        console.log('Waiting for map style to load...');
        if (this.map.isStyleLoaded()) {
            return true;
        }

        return new Promise(resolve => {
            const timeout = window.setTimeout(() => {
                cleanup();
                console.warn(`Timed out waiting for map style ${mapStyle?.id || 'unknown'} to load.`);
                resolve(false);
            }, timeoutMs);
            const cleanup = () => {
                window.clearTimeout(timeout);
                this.map.off('style.load', handleLoad);
                this.map.off('error', handleError);
            };
            const handleLoad = () => {
                console.log('Map style loaded successfully.');
                cleanup();
                resolve(true);
            };
            const handleError = (event) => {
                console.warn(`Map style ${mapStyle?.id || 'unknown'} emitted an error while loading:`, event?.error || event);
            };

            this.map.once('style.load', handleLoad);
            this.map.on('error', handleError);
        });
    }

    async _setStyleAndWait(mapStyle, timeoutMs = 10000) {
        return new Promise(resolve => {
            const timeout = window.setTimeout(() => {
                cleanup();
                console.warn(`Timed out waiting for map style ${mapStyle?.id || 'unknown'} to load.`);
                resolve(false);
            }, timeoutMs);
            const cleanup = () => {
                window.clearTimeout(timeout);
                this.map.off('style.load', handleLoad);
                this.map.off('error', handleError);
            };
            const handleLoad = () => {
                cleanup();
                resolve(true);
            };
            const handleError = (event) => {
                console.warn(`Map style ${mapStyle?.id || 'unknown'} emitted an error while loading:`, event?.error || event);
            };

            this.map.once('style.load', handleLoad);
            this.map.on('error', handleError);

            try {
                this.map.setStyle(MapRenderer.getMapStyleValue(mapStyle));
            } catch (error) {
                cleanup();
                console.warn(`Unable to apply map style ${mapStyle?.id || 'unknown'}:`, error);
                resolve(false);
            }
        });
    }

    async _fallbackToDefaultStyle() {
        const fallbackStyle = MapRenderer.getMapStyle(MapRenderer.getDefaultMapStyleId());
        if (!fallbackStyle || fallbackStyle.id === this.currentMapStyle?.id) {
            return false;
        }

        console.warn(`Falling back to map style ${fallbackStyle.id}.`);
        const loaded = await this._setStyleAndWait(fallbackStyle, 10000);
        if (loaded) {
            this.currentMapStyle = fallbackStyle;
            this.viewState.mapStyleId = fallbackStyle.id;
            this._persistMapStyleSelection(fallbackStyle.id);
        }
        return loaded;
    }

    _persistMapStyleSelection(mapStyleId) {
        window.reittiActiveMapStyleId = mapStyleId;
        window.localStorage?.setItem('mapStyleId', mapStyleId);
        const styleSelect = document.getElementById('map-style-select');
        if (styleSelect) {
            styleSelect.value = mapStyleId;
        }
        const settingsStyleSelect = document.getElementById('settings-map-style-select');
        if (settingsStyleSelect) {
            settingsStyleSelect.value = mapStyleId;
        }
    }

    async _switchMapStyle(mapStyleId) {
        const nextStyle = MapRenderer.getMapStyle(mapStyleId);
        if (!nextStyle || nextStyle.id === this.currentMapStyle?.id) return true;

        const previousStyle = this.currentMapStyle;
        this.terrainLayer = null;
        this._removeEnhancementImagery();
        this._clearEnhancementBuildings3d();
        this._resolvedSatTemplate = null;
        this._resolvedSatTemplatePromise = null;
        this._removeSatelliteBuildingsLayer();
        this.satelliteHiddenPaintProperties.clear();
        this._buildingBaseOpacities.clear();
        this._enhancedBuildingLayers.clear();
        this._lastBuildingPitchOpacity = null;
        this.element.classList.add('is-loading');

        let loaded = await this._setStyleAndWait(nextStyle);
        if (loaded) {
            this.currentMapStyle = nextStyle;
            this.element.classList.remove('is-loading');
            return true;
        }

        if (previousStyle) {
            console.warn(`Restoring previous map style ${previousStyle.id}.`);
            loaded = await this._setStyleAndWait(previousStyle, 10000);
            if (loaded) {
                this.currentMapStyle = previousStyle;
                this._persistMapStyleSelection(previousStyle.id);
            }
        }

        this.element.classList.remove('is-loading');
        return false;
    }

    setGpsDataManagers(managers) {
        // Deduplicate by manager.id, preserving order
        const seen = new Set();
        const unique = [];
        for (const m of managers) {
            if (!seen.has(m.id)) {
                seen.add(m.id);
                unique.push(m);
            }
        }
        this.gpsDataManagers = unique.reverse();
        this.bounds = [];
        this._layerContextKey = null;
        this._cachedVisitPlaces.clear();
        this._cachedFilteredPolygons.clear();
    }

    fitMapToBounds(bounds, fitConfig = null) {
        this.map.stop();
        const containerWidth = this.map.getContainer().clientWidth;
        const config = { ...(fitConfig || this.viewConfig.fitConfig) };
        if (containerWidth < 600) {
            config.padding = { top: 20, bottom: 20, right: 20, left: 20 };
        }
        this.map.fitBounds(bounds, config);
    }

    setLiveMode(active) {
        this.liveMode = active;
        if (active
            && this.element.classList.contains('is-loaded')
            && this.gpsDataManagers.length > 0) {
            // No data reload happens when live mode starts (e.g. the selected
            // date is already today), so force the latest-location fit here.
            this._pendingLiveFit = false;
            this._doRefitBounds({ forceLatestFit: true });
        } else {
            // Live mode can start before the first data arrives (magic links).
            // Defer the forced fit until finishedLoading() runs.
            this._pendingLiveFit = active;
        }
    }

    flyTo(config) {
        this.map.stop();
        this.map.flyTo(config);
    }

    finishedLoading() {
        console.log('Finished loading map data');

        const performFit = async () => {
            try {
                await this._initialLoadPromise;
                const forceLatestFit = this._pendingLiveFit;
                this._pendingLiveFit = false;
                this._doRefitBounds({ forceLatestFit });
                this.element.classList.remove('is-loading');
                this.element.classList.add('is-loaded');
            } catch (error) {
                console.error("Error during performFit:", error);
            }
        };

        return performFit();
    }

    _doRefitBounds(options = {}) {
        const visibleManagers = this._getVisibleManagers();
        const forceLatestFit = options.forceLatestFit === true;

        let cameraHandled = false;
        if (this.liveMode) {
            const latestPoints = this._collectLatestPoints(visibleManagers);
            cameraHandled = this._fitToLatestLocations(latestPoints, { force: forceLatestFit });
        }

        if (!cameraHandled) {
            this.bounds = [];
            console.log('Attempting to fit bounds...');
            visibleManagers.forEach(manager => this._extendBounds(manager.bounds));
            console.log('Bounds calculated:', this.bounds);

            if (this.bounds.length === 0) {
                this._flyToHomeLocation();
            } else {
                this.fitMapToBounds(this.bounds);
            }
        }

        if (this.map.isMoving()) {
            this.map.once('idle', () => {
                console.log('Idle after fit, rebuilding layers...');

                this._layerContextKey = null;
                this._buildLayers();
            });
        } else {
            this._layerContextKey = null;
            this._buildLayers();
        }
    }

    _getVisibleManagers() {
        return this.gpsDataManagers
            .filter(manager => this.selectedManager == null || manager.id === this.selectedManager);
    }

    _collectLatestPoints(managers) {
        const points = [];
        const seen = new Set();
        managers.forEach(manager => {
            const latest = manager.lastLocation;
            if (!latest || typeof latest.latitude !== 'number' || typeof latest.longitude !== 'number') return;
            const key = `${latest.latitude.toFixed(5)},${latest.longitude.toFixed(5)}`;
            if (seen.has(key)) return;
            seen.add(key);
            points.push(latest);
        });
        return points;
    }

    _fitToLatestLocations(points, { force = false } = {}) {
        if (!points || points.length === 0) return false;

        if (points.length === 1) {
            const point = points[0];
            if (!force) {
                const bounds = this.map.getBounds();
                if (bounds && bounds.contains([point.longitude, point.latitude])) {
                    return true; // Latest point already in view, leave the camera alone
                }
            }
            this.map.stop();
            this.map.easeTo({
                center: [point.longitude, point.latitude],
                zoom: this.liveFitConfig.maxZoom,
                duration: this.liveFitConfig.duration,
                essential: this.liveFitConfig.essential
            });
            return true;
        }

        let anyOutside = false;
        const currentBounds = this.map.getBounds();
        const lngLatBounds = new maplibregl.LngLatBounds();
        points.forEach(point => {
            lngLatBounds.extend([point.longitude, point.latitude]);
            if (currentBounds && !currentBounds.contains([point.longitude, point.latitude])) {
                anyOutside = true;
            }
        });

        if (!force && !anyOutside) {
            return true; // All latest points already in view, leave the camera alone
        }

        this.fitMapToBounds(lngLatBounds, this.liveFitConfig);
        return true;
    }

    reset() {
        this.highlightLayer = null;
        this._layerInstances = [];
        this._layerContextKey = null;
        this.deckOverlay.setProps({layers: this._composeWithExtensionLayers([])});
        this._tripTransitionFilter = null;
        this._transitionSignature = null;
        this._clearTransitionMarkers();
    }
    setBearing(number) {
        this.map.easeTo({
            bearing: number,
            duration: 500, // Mapbox uses 'duration' in ms
            essential: true
        });
    }

    setPhotos(photos) {
        this.photosManager.setPhotos(photos);
    }

    setShowTransportModes(value) {
        this.showTransportModes = !!value;
        this._layerContextKey = null;
        this._buildLayers();
    }

    _hexToRgbArray(hex) {
        if (!hex || typeof hex !== 'string') return null;
        const clean = hex.replace('#', '');
        if (clean.length !== 6) return null;
        const r = parseInt(clean.slice(0, 2), 16);
        const g = parseInt(clean.slice(2, 4), 16);
        const b = parseInt(clean.slice(4, 6), 16);
        if (isNaN(r) || isNaN(g) || isNaN(b)) return null;
        return [r, g, b];
    }

    _clearTransitionMarkers() {
        this.transitionMarkers.forEach(m => m.remove());
        this.transitionMarkers = [];
    }

    setTripTransitionFilter(filter) {
        this._tripTransitionFilter = filter || null;
        this._applyTransitionFilter();
    }

    _applyTransitionFilter() {
        const filter = this._tripTransitionFilter;
        this.transitionMarkers.forEach(marker => {
            const el = marker.getElement();
            if (!el) return;
            const matches = !filter
                || (String(el.dataset.managerId) === String(filter.managerId)
                    && Number(el.dataset.time) >= filter.startTime
                    && Number(el.dataset.time) <= filter.endTime);
            el.classList.toggle('is-dimmed', !matches);
        });
    }

    _syncTransitionMarkers() {
        console.log('Syncing transition markers...');
        if (!this.showTransportModes || this.viewState.aggregated || this._currentZoom < 12) {
            this._clearTransitionMarkers();
            this._transitionSignature = null;
            return;
        }

        const desired = [];
        this.gpsDataManagers
            .filter(manager => this.selectedManager == null || manager.id === this.selectedManager)
            .forEach(manager => {
                const totalSpan = (manager.maxTimestamp && manager.minTimestamp) ? (manager.maxTimestamp - manager.minTimestamp) : 0;
                if (totalSpan > 7 * 86400) return;

                const transitions = manager.getTransitions ? manager.getTransitions() : [];
                transitions.forEach(t => desired.push({transition: t, managerId: manager.id}));
            });

        const signature = desired
            .map(d => `${d.managerId}:${d.transition.time}:${d.transition.lng},${d.transition.lat}:${d.transition.from.mode}>${d.transition.to.mode}`)
            .join('|');
        if (signature === this._transitionSignature) {
            this._applyTransitionFilter();
            return;
        }
        this._transitionSignature = signature;

        this._clearTransitionMarkers();
        desired.forEach(d => {
            this.transitionMarkers.push(this._createTransitionMarker(d.transition, d.managerId));
        });
        if (this._tripTransitionFilter && this.transitionMarkers.length > 0) {
            // Flush pending styles so the filter toggle below animates on
            // freshly created elements instead of popping to the final state.
            void this.transitionMarkers[0].getElement().offsetWidth;
        }
        this._applyTransitionFilter();
    }

    _createTransitionMarker(transition, managerId) {
        const el = document.createElement('div');
        el.className = 'mode-transition-pill';
        el.dataset.managerId = managerId;
        el.dataset.time = transition.time;

        // Visual pill lives in an inner element: MapLibre writes inline
        // opacity on the marker element, which would override the CSS fade.
        const body = document.createElement('div');
        body.className = 'mode-transition-pill-body';
        body.innerHTML = `
            <span class="mode-icon">${this._iconHtml(transition.from)}</span>
            <span class="transition-arrow">›</span>
            <span class="mode-icon">${this._iconHtml(transition.to)}</span>
        `;
        el.appendChild(body);

        const marker = new maplibregl.Marker({element: el, anchor: 'center'})
            .setLngLat([transition.lng, transition.lat])
            .addTo(this.map);

        const popup = new maplibregl.Popup({offset: 12, closeButton: false, closeOnClick: false});
        let popupOpen = false;
        const closePopup = () => {
            if (popupOpen) {
                popup.remove();
                popupOpen = false;
            }
        };
        const openPopup = () => {
            if (!popupOpen) {
                popup.setLngLat([transition.lng, transition.lat])
                    .setHTML(this._transitionPopupHtml(transition))
                    .addTo(this.map);
                popupOpen = true;
            }
        };

        el.addEventListener('mouseenter', openPopup);
        el.addEventListener('mouseleave', closePopup);
        popup.on('close', () => { popupOpen = false; });

        const removeOnInteraction = () => closePopup();
        this.map.on('click', removeOnInteraction);
        this.map.on('dragstart', removeOnInteraction);

        // Cleanup when marker is removed
        const origRemove = marker.remove.bind(marker);
        marker.remove = () => {
            closePopup();
            this.map.off('click', removeOnInteraction);
            this.map.off('dragstart', removeOnInteraction);
            origRemove();
        };

        return marker;
    }

    _getDefaultIcon(modeName) {
        switch (modeName) {
            case 'WALKING':
                return 'lni-user-4'
            case 'CYCLING':
            case 'SCOOTER':
                return 'lni-bike';
            case 'TRANSIT':
            case 'BUS':
                return 'lni-bus-1';
            case 'TRAIN':
                return 'lni-train-1';
            case 'SHIP':
                return 'lni-ship-1';
            case 'DRIVING':
                return 'lni-car-2';
            case 'MOTORCYCLE':
                return 'lni-scoter';
            default:
                return ''
        }
    }

    _iconHtml(mode) {
        const icon = mode && mode.icon ? mode.icon : this._getDefaultIcon(mode?.mode);
        const color = mode && mode.color ? mode.color : '#f1ba63';
        return `<i class="lni ${icon}" style="color:${color}"></i>`;
    }

    _transitionPopupHtml(transition) {
        const from = transition.from;
        const to = transition.to;
        const time = transition.time ? new Date(transition.time * 1000).toLocaleString() : '';
        const head = time ? `<div class="sel-info-head">
                <div class="sel-info-title">${time}</div>
            </div>` : '';
        return `<div class="map-popup">
            ${head}
            <div class="sel-info-row">
                <span class="k">${t('map.transition.from')}:</span>
                <span class="v">${this._iconHtml(from)} ${t('transportation.mode.'+from.mode+'.name')}</span>
            </div>
            <div class="sel-info-row">
                <span class="k">${t('map.transition.to')}:</span>
                <span class="v">${this._iconHtml(to)} ${t('transportation.mode.'+to.mode+'.name')}</span>
            </div>
        </div>`;
    }

    enableAvatars(todayStart = null, todayEnd = null) {
        this.showAvatars = true;
        const visibleManagers = this._getVisibleManagers();
        const visibleIds = new Set(visibleManagers.map(manager => manager.id));

        // Remove markers for managers that are no longer visible
        for (const [managerId, marker] of this.avatarMarkers) {
            if (!visibleIds.has(managerId)) {
                marker.remove();
                this.avatarMarkers.delete(managerId);
            }
        }

        visibleManagers.forEach(manager => {
            const userConfig = manager.config;
            const latestLocation = manager.lastLocation;
            if (todayStart !== null && todayEnd !== null) {
                if (!latestLocation) return;
                const locMs = new Date(latestLocation.timestamp).getTime();
                if (locMs < todayStart || locMs > todayEnd) {
                    return; // we skip the avatar marker since it is not today
                }
            }

            if (latestLocation && userConfig?.showAvatar && this.avatarMarkers.get(manager.id) == null) {
                this.addAvatarMarker(
                    manager.id, // Add user ID
                    latestLocation.latitude,
                    latestLocation.longitude,
                    {
                        avatarUrl: userConfig.avatarUrl ? window.contextPath + userConfig.avatarUrl : null,
                        avatarFallback: userConfig.avatarFallback,
                        displayName: userConfig.displayName,
                        timestamp: latestLocation.timestamp,
                        color: userConfig.color
                    }
                );
            }
        });
    }

    disableAvatars() {
        this.showAvatars = false;
        this.removeAvatarMarkers();
    }

    _sortedExtensionGroups(groups) {
        return Array.from(groups.entries())
            .sort(([firstKey, first], [secondKey, second]) =>
                this._extensionPlacementRank(first.placement) - this._extensionPlacementRank(second.placement)
                || (first.zIndex ?? 0) - (second.zIndex ?? 0)
                || firstKey.localeCompare(secondKey));
    }

    _extensionDeckLayers() {
        return this._sortedExtensionGroups(this._extensionPointLayers)
            .flatMap(([, entry]) => entry.layers);
    }

    _composeWithExtensionLayers(coreLayers) {
        const groups = this._sortedExtensionGroups(this._extensionLayers)
            .map(([key, entry]) => ({key, ...entry}));
        const belowPaths = groups
            .filter(group => group.placement === 'below-paths')
            .flatMap(group => group.layers);
        const remaining = groups
            .filter(group => group.placement !== 'below-paths')
            .flatMap(group => group.layers);
        const hasTerrain = this.terrainLayer && coreLayers[0] === this.terrainLayer;
        const terrain = hasTerrain ? [coreLayers[0]] : [];
        const core = hasTerrain ? coreLayers.slice(1) : coreLayers;
        return terrain.concat(belowPaths, core, remaining);
    }

    _refreshExtensionLayers() {
        this.deckOverlay.setProps({
            layers: this._composeWithExtensionLayers(this._layerInstances)
        });
        if (this.extensionDeckOverlay) {
            this.extensionDeckOverlay.setProps({layers: this._extensionDeckLayers()});
        }
    }

    setExtensionLayers(key, layers, options = {}) {
        const list = layers == null ? [] : (Array.isArray(layers) ? layers : [layers]);
        const pointLayers = list.filter(layer => typeof layer?.props?.getPosition === 'function');
        const geometryLayers = list.filter(layer => typeof layer?.props?.getPosition !== 'function');
        const entry = {
            placement: options.placement || 'top',
            zIndex: Number.isFinite(options.zIndex) ? options.zIndex : 0
        };
        if (pointLayers.length === 0) {
            this._extensionPointLayers.delete(key);
        } else {
            this._extensionPointLayers.set(key, {...entry, layers: pointLayers});
        }
        if (geometryLayers.length === 0) {
            this._extensionLayers.delete(key);
        } else {
            this._extensionLayers.set(key, {...entry, layers: geometryLayers});
        }
        if (pointLayers.length > 0) {
            this._ensureExtensionDeckOverlay();
        }
        this._refreshExtensionLayers();
    }

    showExtensionPopup(ownerKey, position, content, onClose = null) {
        this.closeExtensionPopup();
        this._extensionPopupOwner = ownerKey;
        this._extensionPopupOnClose = onClose;
        const popup = new maplibregl.Popup({
            closeButton: true,
            closeOnClick: false,
            maxWidth: '340px',
            className: 'extension-entity-popup'
        });
        popup.on('close', () => {
            if (this.extensionPopup !== popup) return;
            this.extensionPopup = null;
            this._extensionPopupOwner = null;
            const callback = this._extensionPopupOnClose;
            this._extensionPopupOnClose = null;
            callback?.();
        });
        this.extensionPopup = popup;
        popup.setLngLat(position.slice(0, 2)).setDOMContent(content).addTo(this.map);
    }

    updateExtensionPopup(ownerKey, position) {
        if (this._extensionPopupOwner !== ownerKey || !this.extensionPopup) return;
        this.extensionPopup.setLngLat(position.slice(0, 2));
    }

    closeExtensionPopup(ownerKey = null) {
        if (ownerKey != null && this._extensionPopupOwner !== ownerKey) return;
        const popup = this.extensionPopup;
        const callback = this._extensionPopupOnClose;
        this.extensionPopup = null;
        this._extensionPopupOwner = null;
        this._extensionPopupOnClose = null;
        popup?.remove();
        callback?.();
    }

    addDestroyListener(listener) {
        this._destroyListeners.add(listener);
        return () => this._destroyListeners.delete(listener);
    }

    addStyleChangeListener(listener) {
        this._styleChangeListeners.add(listener);
        return () => this._styleChangeListeners.delete(listener);
    }

    addTerrainChangeListener(listener) {
        this._terrainChangeListeners.add(listener);
        return () => this._terrainChangeListeners.delete(listener);
    }

    _notifyTerrainChange() {
        this._terrainChangeListeners.forEach(listener => {
            try {
                listener();
            } catch (error) {
                console.warn('Map terrain change listener failed', error);
            }
        });
    }

    getViewport() {
        const bounds = this.map.getBounds();
        const canvas = this.map.getCanvas();
        return {
            bbox: [bounds.getWest(), bounds.getSouth(), bounds.getEast(), bounds.getNorth()],
            zoom: this.map.getZoom(),
            width: canvas.clientWidth,
            height: canvas.clientHeight
        };
    }

    destroy() {
        this._destroyListeners.forEach(listener => listener());
        this._destroyListeners.clear();
        this._styleChangeListeners.clear();
        this._terrainChangeListeners.clear();
        this._extensionLayers.clear();
        this._extensionPointLayers.clear();
        if (this._enhancementTimer) clearTimeout(this._enhancementTimer);
        this._removeEnhancementImagery();
        this._clearEnhancementBuildings3d();
        this._resolvedSatTemplate = null;
        this._resolvedSatTemplatePromise = null;
        this._removeSatelliteBuildingsLayer();
        this.closeExtensionPopup();
        this.map.remove();
        this.gpsDataManagers.forEach(manager => manager.destroy());
    }

    /**
     * Provides a way for external controllers to listen to map events
     * without accessing the internal map object directly.
     * @param {string} type - The event type (e.g., 'dragstart', 'zoomstart').
     * @param {function} listener - The callback function.
     */
    on(type, listener) {
        this.map.on(type, listener);
    }

    off(type, listener) {
        this.map.off(type, listener);
    }

    /**
     * Returns the current camera state of the map.
     * Useful for saving a view to return to later.
     */
    getCameraState() {
        return {
            center: this.map.getCenter(),
            zoom: this.map.getZoom(),
            pitch: this.map.getPitch(),
            bearing: this.map.getBearing()
        };
    }

    _shouldAllowPitchAndBearing() {
        return this.viewState.is3d && !(this.viewState.renderGlobe && this.map.getZoom() < 12);
    }

    _syncPitchBearingState(animate = true) {
        if (!this.map) return;

        const shouldAllow = this._shouldAllowPitchAndBearing();
        const wasAllowed = this._pitchBearingAllowed;

        if (shouldAllow === wasAllowed) return;

        this._pitchBearingAllowed = shouldAllow;

        if (shouldAllow) {
            this.map.dragRotate.enable();
            this.map.touchZoomRotate.enableRotation();
            this.map.easeTo({ pitch: 45, bearing: 0, duration: 500, essential: true });
        } else {
            this.map.dragRotate.disable();
            this.map.touchZoomRotate.disableRotation();
            if (this.map.getPitch() !== 0 || this.map.getBearing() !== 0) {
                if (animate) {
                    this.map.easeTo({ pitch: 0, bearing: 0, duration: 500, essential: true });
                } else {
                    this.map.jumpTo({ pitch: 0, bearing: 0 });
                }
            }
        }
        this._updateBuildingOpacityForPitch(true);
    }

    _updateLayers() {

        const allLayers = [];

        if (this.viewState.renderTerrain) {
            allLayers.push(this.terrainLayer);
        }

        this.gpsDataManagers.forEach(manager => {
            const layerKey = `${manager.id}-${this.viewState.aggregated ? 'agg' : 'lin'}-${this.viewState.renderTerrain ? 'terrain' : 'flat'}`;
            const totalTimeSpanSec = this.viewState.aggregated ? 24 * 60 * 60 : manager.maxTimestamp - manager.minTimestamp;
            const calculatedTrail = Math.max(1800, totalTimeSpanSec * 0.02);
            if (manager.cursor > 0) {
                if (this.viewState.viewMode === 'BUNDLED') {
                    allLayers.push(...this._getBundleLayers(layerKey, manager));
                } else {
                    const buffer = this.viewState.viewMode === 'LINEAR' ? 'cleaned' : 'raw';
                    const cursor = this.viewState.viewMode === 'LINEAR' ? manager.cleanedCursor : manager.cursor;
                    const extensions = this.viewState.renderTerrain ? [new deck._TerrainExtension({elevationLayerId: 'terrain-loader'})] : [];
                    const layerData = manager.getLayerData(buffer, this.viewState.aggregated);
                    allLayers.push(new deck.PathLayer({
                        id: `paths-static-fixed-${layerKey}`,
                        data: layerData,
                        positionFormat: 'XYZ',
                        getColor: [...manager.color, this.deckParams.trips.staticPathOpacity],
                        getWidth: this.deckParams.trips.staticPathWidth,
                        widthMinPixels: this.deckParams.trips.staticPathWidth,
                        visibility: true,
                        capRounded: true,
                        jointRounded: true,
                        extensions: extensions,
                        terrainDrawMode: this.viewState.renderTerrain ? 'offset' : undefined,
                        parameters: {
                            depthTest: true,
                            polygonOffsetFill: true
                        },
                        updateTriggers: {
                            data: [manager.buffer?.length, buffer],
                            getPath: [cursor, buffer, this.viewState.renderTerrain],
                            extensions: [this.viewState.renderTerrain],
                            getTimestamps: [this.viewState.aggregated],
                            getColor: [manager.color],
                        }
                    }));
                    if (this.viewState.animating) {
                        // SHADOW TRIP (Animated)
                        allLayers.push(new deck.TripsLayer({
                            id: `trips-shadow-${layerKey}`,
                            data: layerData,
                            positionFormat: 'XYZ',
                            getColor: manager.color,
                            opacity: this.deckParams.trips.shadowOpacity,
                            widthMinPixels: this.deckParams.trips.shadowWidth,
                            trailLength: calculatedTrail,
                            visibility: this.viewState.animating,
                            currentTime: this.viewState.currentTime,
                            capRounded: true,
                            jointRounded: true,
                            parameters: {depthTest: false},
                            extensions: extensions,
                            terrainDrawMode: this.viewState.renderTerrain ? 'offset' : undefined,
                            updateTriggers: {
                                data: [manager.buffer?.length, buffer],
                                getPath: [cursor, buffer, this.viewState.renderTerrain],
                                extensions: [this.viewState.renderTerrain],
                                getTimestamps: [this.viewState.aggregated],
                                visibility: [this.viewState.animating],
                            }
                        }));

                        allLayers.push(new deck.TripsLayer({
                            id: `trips-core-${layerKey}`,
                            data: layerData,
                            positionFormat: 'XYZ',
                            getColor: [255, 255, 255, 100],
                            opacity: this.deckParams.trips.cometOpacity * this.viewState.animating,
                            widthMinPixels: this.deckParams.trips.cometWidth,
                            trailLength: calculatedTrail * 1.2,
                            currentTime: this.viewState.currentTime,
                            capRounded: true,
                            jointRounded: true,
                            extensions: extensions,
                            terrainDrawMode: this.viewState.renderTerrain ? 'offset' : undefined,
                            updateTriggers: {
                                data: [manager.buffer?.length, buffer],
                                extensions: [this.viewState.renderTerrain],
                                getPath: [cursor, buffer, this.viewState.renderTerrain],
                                currentTime: [this.viewState.currentTime],
                                getTimestamps: [this.viewState.aggregated],
                            }
                        }));
                    }
                }
            }
            allLayers.push(...this._getVisitLayers(layerKey, manager));
        })

        if (this.highlightLayer) {
            allLayers.push(this.highlightLayer);
        }
        this.deckOverlay.setProps({
            layers: allLayers
        })
    }

    _buildBundleLayers(layerKey, manager, extensions, terrainDrawMode, calculatedTrail) {
        if (manager.loadingState !== 'complete' || !manager.snappedBuffer || manager.snappedBuffer.length === 0) {
            return [];
        }

        // Single cached call per build
        const layerData = this._getCachedLayerData(manager, 'bundled', this.viewState.aggregated);
        const color = manager.color;
        const dp = this.deckParams.bundled;
        const isAnimating = this.viewState.animating;
        const currentTime = this.viewState.currentTime;

        const layers = [];

        // Static bundled path — millions of points, only built on structural change
        layers.push(new deck.PathLayer({
            id: `bundled-paths-static-${layerKey}`,
            data: this._stripForPathLayer(layerData),          // ← strip getTimestamps
            positionFormat: 'XY',
            getColor: [...color, dp.staticPathOpacity],
            widthMinPixels: dp.staticPathWidth,
            capRounded: true,
            jointRounded: true,
            depthTest: false,
            extensions: extensions,
            terrainDrawMode: 'offset',
            updateTriggers: {
                data: [manager.snappedVersion, this.viewState.aggregated],
                getPath: [manager.snappedVersion, this.viewState.aggregated],
                getColor: [color],
            }
        }));



        // Semi-transparent overlay path
        layers.push(new deck.PathLayer({
            id: `bundled-path-${layerKey}`,
            data: this._stripForPathLayer(layerData),          // ← strip getTimestamps
            positionFormat: 'XY',
            widthMinPixels: dp.pathWidth,
            getColor: [...color, dp.pathOpacity],
            parameters: {
                blendFunc: [770, 1],
                blendEquation: 32774,
                depthTest: false
            },
            capRounded: true,
            jointRounded: true,
            extensions: extensions,
            terrainDrawMode: 'offset',
            updateTriggers: {
                data: [manager.snappedVersion],
                getPath: [manager.snappedVersion],
            }
        }));

        // Traveled ground (Animated) - never-fading trail at default alpha
        layers.push(new deck.TripsLayer({
            id: `bundled-path-traveled-${layerKey}`,
            data: layerData,                                  // ← keep getTimestamps
            positionFormat: 'XY',
            getColor: color,
            opacity: this.deckParams.trips.traveledOpacity,
            visible: isAnimating,
            widthMinPixels: this.deckParams.bundled.staticPathWidth,
            trailLength: 999999999,
            currentTime: currentTime,
            capRounded: true,
            jointRounded: true,
            parameters: { depthTest: false },
            extensions: extensions,
            terrainDrawMode: 'offset',
            updateTriggers: {
                data: [manager.snappedVersion],
                getPath: [manager.snappedVersion],
                currentTime: [currentTime],
            }
        }));

        // Shadow trip (animated)
        layers.push(new deck.TripsLayer({
            id: `bundled-path-shadow-${layerKey}`,
            data: layerData,                                  // ← keep getTimestamps
            positionFormat: 'XY',
            getColor: [255, 255, 255],
            opacity: dp.shadowOpacity,
            visible: isAnimating,
            widthMinPixels: dp.shadowWidth,
            trailLength: calculatedTrail * 1.2,
            currentTime: currentTime,
            capRounded: true,
            jointRounded: true,
            parameters: { depthTest: false },
            extensions: extensions,
            terrainDrawMode: 'offset',
            updateTriggers: {
                data: [manager.snappedVersion],
                getPath: [manager.snappedVersion],
                currentTime: [currentTime],
                // Removed: nothing was invalid here, already clean
            }
        }));

// Core trip (animated)
        layers.push(new deck.TripsLayer({
            id: `bundled-path-core-${layerKey}`,
            data: layerData,                                  // ← keep getTimestamps
            positionFormat: 'XY',
            getColor: color,
            opacity: dp.cometOpacity,
            visible: isAnimating,
            widthMinPixels: dp.cometWidth,
            trailLength: calculatedTrail,
            currentTime: currentTime,
            capRounded: true,
            jointRounded: true,
            depthTest: false,
            blendFunc: [770, 771],
            blendEquation: 32774,
            extensions: extensions,
            terrainDrawMode: 'offset',
            updateTriggers: {
                data: [manager.snappedVersion],
                getPath: [manager.snappedVersion],
                currentTime: [currentTime],
            }
        }));
        layers.push(this._buildCurrentPositionHaloLayer(manager));
        layers.push(this._buildCurrentPositionLayer(manager));

        return layers;
    }

    _buildVisitLayers(layerKey, manager, extensions, terrainDrawMode) {
        if (manager.visits === undefined) return [];

        const {places, filteredPolygons} = this._getCachedVisitPlaces(manager);
        const isOverview = !this.viewState.animating;
        const currentTime = this.viewState.currentTime;
        const zoom = this._currentZoom;
        const color = manager.color;
        const dp = this.deckParams.visits;

        return [
            new deck.PolygonLayer({
                id: `visit-polygons-${layerKey}`,
                data: filteredPolygons, // STABLE cached ref
                getPolygon: d => {
                    if (!d.polygon || !Array.isArray(d.polygon)) return [];
                    return d.polygon.map(point => [point.longitude, point.latitude]);
                },
                getFillColor: d => [...color, dp.polygonOpacity],
                getLineColor: d => [...color, 255],
                pickable: true,
                depthTest: true,
                onHover: info => this._updateTooltip(info),
                visible: isOverview && zoom > dp.polygonMinZoom,
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getFillColor: [currentTime],
                    visible: [isOverview, zoom],
                    data: manager.visits?.length
                }
            }),
            new deck.ScatterplotLayer({
                id: `place-outer-circles-${layerKey}`,
                data: places, // STABLE cached ref
                getPosition: d => d.coordinates,
                getRadius: d => {
                    if (isOverview && zoom > dp.polygonMinZoom && d.polygon) return 0;
                    const duration = isOverview
                        ? (d.totalDurationSec || 0)
                        : this._getActiveVisitEffect(d).seconds;
                    if (duration <= 0) return 0;
                    const minRadius = isOverview ? dp.radius : (dp.radius * 1.5);
                    const maxRadius = isOverview ? 100 : 150;
                    const scalingFactor = isOverview ? 0.8 : 1.2;
                    return Math.min(minRadius + (Math.sqrt(duration) * scalingFactor), maxRadius);
                },
                getFillColor: d => [...color, isOverview ? dp.opacity : (this._getActiveVisitEffect(d).opacity * dp.opacity)],
                getLineColor: d => [...color, 255],
                stroked: true,
                getLineWidth: dp.lineWidth,
                pickable: true,
                depthTest: true,
                onHover: info => this._updateTooltip(info),
                visible: !isOverview || (isOverview && zoom > dp.minZoom),
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getRadius: [currentTime, isOverview, zoom],
                    getFillColor: [currentTime, isOverview],
                    data: manager.visits?.length
                },
                transitions: {
                    getRadius: {
                        type: 'spring',
                        stiffness: 0.1,
                        damping: 0.15,
                        enter: d => [0]
                    }
                }
            }),
            new deck.ScatterplotLayer({
                id: `place-inner-circles-${layerKey}`,
                data: places, // STABLE cached ref
                getPosition: d => d.coordinates,
                getRadius: d => {
                    if (isOverview && zoom > dp.polygonMinZoom && d.polygon) return 0;
                    return 8;
                },
                stroked: true,
                lineWidthMinPixels: dp.lineWidth,
                depthTest: false,
                getLineColor: d => {
                    const isActive = d.activeRanges.some(r => currentTime >= r.start && currentTime <= r.end);
                    const alpha = (isOverview || isActive) ? 255 : 0;
                    return [0, 0, 0, alpha];
                },
                getFillColor: d => {
                    const isActive = d.activeRanges.some(r => currentTime >= r.start && currentTime <= r.end);
                    const alpha = (isOverview || isActive) ? 255 : 0;
                    return [255, 255, 255, alpha];
                },
                extensions: extensions,
                terrainDrawMode: terrainDrawMode,
                updateTriggers: {
                    getRadius: [currentTime, isOverview, zoom],
                    getFillColor: [currentTime, isOverview],
                    getLineColor: [currentTime, isOverview],
                    data: manager.visits?.length
                },
                pickable: true,
                onHover: info => this._updateTooltip(info),
            })
        ];
    }

    _headPositionsFor(manager) {
        // Aggregate mode animates many trail segments simultaneously and
        // scanning them per frame is too expensive, so no beacon is drawn there.
        if (this.viewState.aggregated) {
            return [];
        }
        const useSmoothed = this.viewState.viewMode === 'SMOOTHED';
        const single = manager.getCurrentPosition(this.viewState.currentTime, false, useSmoothed);
        return single ? [single] : [];
    }

    _buildCurrentPositionLayer(manager) {
        const activeSeg = this.showTransportModes && manager.getActiveSegment ? manager.getActiveSegment(this.viewState.currentTime, this.viewState.aggregated) : null;
        const color = (activeSeg && activeSeg.color) ? (this._hexToRgbArray(activeSeg.color) || manager.color) : manager.color;
        const extensions = this._getTerrainExtensions();
        const terrainDrawMode = this.viewState.renderTerrain ? 'offset' : undefined;

        return new deck.ScatterplotLayer({
            id: `current-position-${manager.id}`,
            data: this._headPositionsFor(manager),
            getPosition: d => {
                const pos = d;
                return pos ? [pos.lng, pos.lat, 0] : null;
            },
            getRadius: 8,
            radiusMinPixels: 5,
            getColor: [color[0], color[1], color[2], 255],
            stroked: true,
            getLineColor: [255, 255, 255, 255],
            lineWidthMinPixels: 3,
            pickable: false,
            depthTest: false,
            parameters: { depthTest: false },
            extensions: extensions,
            terrainDrawMode: terrainDrawMode,
            updateTriggers: {
                getPosition: [this.viewState.currentTime, this.viewState.aggregated],
                getColor: [this.viewState.currentTime, manager.color, activeSeg?.color],
            }
        });
    }

    _buildCurrentPositionHaloLayer(manager) {
        const activeSeg = this.showTransportModes && manager.getActiveSegment ? manager.getActiveSegment(this.viewState.currentTime, this.viewState.aggregated) : null;
        const color = (activeSeg && activeSeg.color) ? (this._hexToRgbArray(activeSeg.color) || manager.color) : manager.color;
        const extensions = this._getTerrainExtensions();
        const terrainDrawMode = this.viewState.renderTerrain ? 'offset' : undefined;

        const phase = 0.5 + 0.5 * Math.sin(performance.now() / 150);
        return new deck.ScatterplotLayer({
            id: `current-position-halo-${manager.id}`,
            data: this._headPositionsFor(manager),
            getPosition: d => {
                const pos = d;
                return pos ? [pos.lng, pos.lat, 0] : null;
            },
            getRadius: 10 + phase * 12,
            radiusUnits: 'pixels',
            getColor: [color[0], color[1], color[2], 230 - phase * 150],
            stroked: false,
            filled: true,
            pickable: false,
            depthTest: false,
            parameters: { depthTest: false },
            extensions: extensions,
            terrainDrawMode: terrainDrawMode,
            updateTriggers: {
                getPosition: [this.viewState.currentTime, this.viewState.aggregated],
                getColor: [this.viewState.currentTime, manager.color, activeSeg?.color],
            }
        });
    }

    async _waitForIdle() {
        if (this.map.loaded() && !this.map.isMoving()) {
            return; // Already idle, resolve immediately
        }
        return new Promise(resolve => this.map.once('idle', resolve));
    }

    _rerenderOverlays() {
        this._buildLayers();
        if (this.showAvatars) this.updateAvatarPositions();
        this.viewConfig.mapDataProviders.forEach(provider => provider.render(this.map));
    }

    _setup = () => {
        this._currentZoom = this.map.getZoom();
        this._prevZoom = this._currentZoom;
        this._zoomDebounceId = null;
        let lastH3Res = this._getTargetH3Resolution(this._currentZoom);


        // -------------------------------------------------------------
        // ZOOM HANDLING
        // Update the stored zoom immediately, but debounce the actual
        // layer update so we don't recreate layers on every zoom frame.
        // -------------------------------------------------------------
        this.map.on('zoom', () => {
            this._currentZoom = this.map.getZoom();

            const currentH3Res = this._getTargetH3Resolution(this._currentZoom);
            if (currentH3Res !== lastH3Res) {
                lastH3Res = currentH3Res;
                if (this.viewState.viewMode === 'H3') {
                    this._layerContextKey = null; // Force rebuild
                    this._buildLayers();
                }
            }

            if (this._zoomDebounceId !== null) {
                clearTimeout(this._zoomDebounceId);
            }
            this._zoomDebounceId = setTimeout(() => {
                this._zoomDebounceId = null;
                this._updateAnimatedLayers();
            }, 100);
        });

        // On zoomend: cancel any pending debounce, do a final update,
        // and sync pitch/bearing state.
        this.map.on('zoomend', () => {
            this._syncPitchBearingState();

            if ((this._prevZoom < 12 && this._currentZoom >= 12) || (this._prevZoom >= 12 && this._currentZoom < 12)) {
                this._layerContextKey = null;
                this._buildLayers();
            } else {
                if (this._zoomDebounceId !== null) {
                    clearTimeout(this._zoomDebounceId);
                    this._zoomDebounceId = null;
                }
                this._updateAnimatedLayers();
            }
            this._prevZoom = this._currentZoom;
            this._syncTransitionMarkers();
            this._scheduleEnhancementSync(0);
            this._flushTiles3dViewport();
        });

        this.map.on('move', () => {
            const now = performance.now();
            if (now - this._lastEnhancementMoveSync >= 250) {
                this._lastEnhancementMoveSync = now;
                this._scheduleEnhancementSync(0);
            }
        });

        this.map.on('moveend', () => {
            this._scheduleEnhancementSync(0);
            this._flushTiles3dViewport();
        });

        this.map.on('pitch', () => {
            this._updateBuildingOpacityForPitch();
        });
        this.map.on('pitchend', () => {
            this._updateBuildingOpacityForPitch();
            this._flushTiles3dViewport();
        });

        // -------------------------------------------------------------
        // PITCH / BEARING GUARD
        // If pitch/bearing is not allowed and globe projection resets
        // the camera, force it back to flat.
        // -------------------------------------------------------------
        this.map.on('zoom', (e) => {
            if (e.originalEvent && !this._pitchBearingAllowed) {
                if (this.map.getPitch() !== 0 || this.map.getBearing() !== 0) {
                    this.map.jumpTo({ pitch: 0, bearing: 0 });
                }
            }
        });

        // -------------------------------------------------------------
        // GLOBE PROJECTION SYNC
        // When the map style finishes loading (which happens again when
        // globe projection activates), force a full layer rebuild so
        // deck.gl picks up the corrected viewport.
        // -------------------------------------------------------------
        this.map.on('style.load', () => {
            console.log('Map style loaded, rebuilding layers for globe sync...');
            this._styleChangeListeners.forEach(listener => {
                try {
                    listener();
                } catch (error) {
                    console.warn('Map style change listener failed', error);
                }
            });
            this._layerContextKey = null; // force full rebuild
            this._buildLayers();
        });

        // -------------------------------------------------------------
        // RESIZE HANDLING
        // Ensure deck.gl stays in sync if the container resizes.
        // The extra idle repaint settles fullscreen changes, so the
        // overlay re-renders once MapLibre has applied the new viewport.
        // -------------------------------------------------------------
        this.map.on('resize', () => {
            this._updateAnimatedLayers();
            this.map.once('idle', () => this.map.triggerRepaint());
        });

        // -------------------------------------------------------------
        // PANORAMAX STREET LEVEL IMAGERY
        // Notify the embedding page when the user clicks Panoramax coverage.
        // -------------------------------------------------------------
        [MapRenderer.PANORAMAX_SEQUENCES_LAYER_ID, MapRenderer.PANORAMAX_PICTURES_LAYER_ID].forEach(layerId => {
            this.map.on('click', layerId, (e) => {
                if (typeof this.onPanoramaxFeatureClick === 'function' && e.lngLat) {
                    e.preventDefault();
                    this.onPanoramaxFeatureClick(e.lngLat);
                }
            });
            this.map.on('mouseenter', layerId, () => {
                this.map.getCanvas().style.cursor = 'pointer';
            });
            this.map.on('mouseleave', layerId, () => {
                this.map.getCanvas().style.cursor = '';
                this._setPanoramaxHighlight(null);
            });
            this.map.on('mousemove', layerId, (e) => {
                if (this._panoramaxHighlightRaf) {
                    cancelAnimationFrame(this._panoramaxHighlightRaf);
                }
                this._panoramaxHighlightRaf = requestAnimationFrame(() => {
                    this._panoramaxHighlightRaf = null;
                    this._setPanoramaxHighlight(e.features?.[0] || null);
                });
            });
        });
        // Clicks next to the thin coverage lines: when the coverage layer is
        // enabled, any map click can be used to open nearby photos.
        this.map.on('click', (e) => {
            if (e.defaultPrevented) return;
            if (typeof this.onPanoramaxMapClick === 'function' && this._isPanoramaxCoverageVisible()) {
                this.onPanoramaxMapClick(e.lngLat);
            }
        });
    };

    _setPanoramaxHighlight(feature) {
        const source = this.map.getSource(MapRenderer.PANORAMAX_HIGHLIGHT_SOURCE_ID);
        if (!source) return;
        source.setData({
            type: 'FeatureCollection',
            features: feature ? [{
                type: 'Feature',
                properties: {},
                geometry: feature.geometry
            }] : []
        });
    }

    _isPanoramaxCoverageVisible() {
        try {
            return !!this.map.getLayer(MapRenderer.PANORAMAX_SEQUENCES_LAYER_ID)
                && this.map.getLayoutProperty(MapRenderer.PANORAMAX_SEQUENCES_LAYER_ID, 'visibility') === 'visible';
        } catch (_) {
            return false;
        }
    }

    _getActiveVisitEffect(visit) {
        const exitFadeDuration = 3000;
        let accumulated = 0;
        let multiplier = 0;

        for (const range of visit.activeRanges) {
            const start = this.viewState.aggregated ? range.startAggregate : range.start;
            const end = this.viewState.aggregated ? range.endAggregate : range.end;
            if (this.viewState.currentTime < start) {
                // Future visit: do nothing
                break;
            } else if (this.viewState.currentTime >= start && this.viewState.currentTime <= end) {
                // Currently visiting: Full size
                accumulated += (this.viewState.currentTime - start);
                multiplier = 1.0;
            } else if (this.viewState.currentTime > end) {
                // Past visit: Add full duration
                accumulated += (end - start);

                // Calculate decay: how recently did we leave?
                const timeSinceLeft = this.viewState.currentTime - end;
                const decay = 1.0 - (timeSinceLeft / exitFadeDuration);

                // We take the "freshest" decay. If we just left, multiplier is near 1.
                // If we left a long time ago, multiplier is 0.
                multiplier = Math.max(multiplier, Math.min(1, decay));
            }
        }

        return {seconds: accumulated, opacity: multiplier};
    }

    _updateTooltip({x, y, object}) {
        const tooltip = document.getElementById('tooltip');
        if (object) {
            const timeMode = window.userSettings?.timeMode || 'TWENTY_FOUR_HOUR';
            const locale = window.userSettings?.selectedLocale;

            const fmtTime = (ts) => {
                const opts = timeMode === 'TWENTY_FOUR_HOUR'
                    ? { hour: '2-digit', minute: '2-digit', hour12: false }
                    : { hour: '2-digit', minute: '2-digit'};
                return new Date(ts).toLocaleTimeString(locale, opts);
            };

            const grouped = new Map();
            object.originalVisits.forEach(v => {
                const day = new Date(v.startTime).toLocaleDateString(locale);
                if (!grouped.has(day)) grouped.set(day, []);
                grouped.get(day).push(v);
            });

            const visitGroupsHtml = [...grouped.entries()].map(([day, visits]) => {
                const fmtDay = new Date(visits[0].startTime).toLocaleDateString(locale, { day: 'numeric', month: 'short' });
                return visits.map((v, i) => `
                <div class="sel-info-row${i > 0 ? ' sel-info-subrow' : ' sel-info-day-lead'}">
                    <span class="k">${i === 0 ? fmtDay : ''}</span>
                    <span class="v mono">${fmtTime(v.startTime)} – ${fmtTime(v.endTime)}</span>
                </div>
                `).join('');
            }).join('');

            tooltip.innerHTML = `
            <div class="map-popup">
                <div class="sel-info-head">
                    <div class="sel-info-title">${object.name == null ? t('place.unknown.label') : object.name}</div>
                </div>
                <div class="sel-info-row">
                    <span class="k">${t('map.popup.labels.total_duration')}</span>
                    <span class="v mono">${humanizeDuration(object.totalDurationSec * 1000, { units: ["d", "h", "m"] , round: true })}</span>
                </div>
                <div class="sel-info-visits">
                    ${visitGroupsHtml}
                </div>
            </div>
        `;
            tooltip.style.display = 'block';
            tooltip.style.left = `${x + 15}px`;
            tooltip.style.top = `${y + 15}px`;
        } else {
            tooltip.style.display = 'none';
        }
    }

    _extendBounds(newBounds) {
        if (newBounds) {
            if (!this.bounds || this.bounds.length === 0) {
                this.bounds = [...newBounds];
                return;
            }

            // 2. Otherwise, compare current vs new to find the extremes
            // this.bounds = [minLng, minLat, maxLng, maxLat]
            this.bounds[0] = Math.min(this.bounds[0], newBounds[0]); // Lowest Lng
            this.bounds[1] = Math.min(this.bounds[1], newBounds[1]); // Lowest Lat
            this.bounds[2] = Math.max(this.bounds[2], newBounds[2]); // Highest Lng
            this.bounds[3] = Math.max(this.bounds[3], newBounds[3]); // Highest Lat
        }
    }

    _flyToHomeLocation() {
        this.map.stop();
        this.map.flyTo({
            center: [window.userSettings.homeLongitude, window.userSettings.homeLatitude],
            zoom: 15
        });
    }

    async _switchProjection(renderGlobe) {
        const targetProjection = renderGlobe ? 'globe' : 'mercator';
        this.map.setProjection({
            type: targetProjection
        });
    }

    static _buildingPitchFade(pitch) {
        const t = Math.min(1, Math.max(0, (pitch - 2) / 16));
        return t * t * (3 - 2 * t);
    }

    static _wrapHeightZoomRamp(rawValue, fallbackValue) {
        if (Array.isArray(rawValue) && rawValue[0] === 'interpolate') {
            return rawValue;
        }
        let targetExpr;
        if (rawValue && typeof rawValue === 'object' && !Array.isArray(rawValue) && typeof rawValue.property === 'string') {
            targetExpr = ['coalesce', ['to-number', ['get', rawValue.property]], fallbackValue];
        } else if (Array.isArray(rawValue) || typeof rawValue === 'number') {
            targetExpr = rawValue;
        } else {
            return rawValue;
        }
        return ['interpolate', ['linear'], ['zoom'], 15, 0, 16, targetExpr];
    }

    static _scaleWidthExpression(widthProp, factor) {
        if (typeof widthProp === 'number') {
            return Math.max(0.4, Math.round(widthProp * factor * 100) / 100);
        }
        if (widthProp && typeof widthProp === 'object' && !Array.isArray(widthProp) && Array.isArray(widthProp.stops)) {
            return {
                ...widthProp,
                stops: widthProp.stops.map(([stopZoom, stopVal]) => [
                    stopZoom,
                    typeof stopVal === 'number' ? Math.round(stopVal * factor * 100) / 100 : stopVal
                ])
            };
        }
        if (Array.isArray(widthProp) && widthProp[0] === 'interpolate' && widthProp.length >= 5) {
            return widthProp.map((item, idx) => (idx >= 3 && idx % 2 === 0 && typeof item === 'number')
                ? Math.round(item * factor * 100) / 100
                : item);
        }
        return widthProp;
    }

    static _isSatelliteRoadOverlayLayer(layer) {
        if (!layer || layer.type !== 'line') return false;
        const id = String(layer.id || '').toLowerCase();
        const sourceLayer = String(layer['source-layer'] || '').toLowerCase();
        if (!sourceLayer.includes('transportation') && !sourceLayer.includes('road')) return false;
        if (id.includes('casing') || id.includes('tunnel') || id.includes('rail')
            || id.includes('hatching') || id.includes('path') || id.includes('steps')
            || id.includes('ferry') || id.includes('link') || id.includes('aeroway')
            || id.includes('pier') || id.includes('service')) {
            return false;
        }
        return id.includes('motorway') || id.includes('trunk') || id.includes('primary')
            || id.includes('secondary') || id.includes('tertiary') || id.includes('minor')
            || id.includes('major');
    }

    _cacheAndSetPaintProperty(layerId, prop, value) {
        const cacheKey = `${layerId}:${prop}`;
        if (!this.satelliteHiddenPaintProperties.has(cacheKey)) {
            this.satelliteHiddenPaintProperties.set(cacheKey, this.map.getPaintProperty(layerId, prop));
        }
        this.map.setPaintProperty(layerId, prop, value);
    }

    _restoreSatellitePaintProperties() {
        for (const [cacheKey, originalValue] of this.satelliteHiddenPaintProperties.entries()) {
            const sep = cacheKey.lastIndexOf(':');
            if (sep <= 0) continue;
            const layerId = cacheKey.slice(0, sep);
            const prop = cacheKey.slice(sep + 1);
            if (!this.map.getLayer || !this.map.getLayer(layerId)) continue;
            try {
                this.map.setPaintProperty(layerId, prop, originalValue);
            } catch (_) {
                // Layer might not accept restoring undefined on some custom styles; ignore
            }
        }
        this.satelliteHiddenPaintProperties.clear();
    }

    _enhanceBuilding3dLayers() {
        if (!this.map || !this.map.getLayer) return;
        const buildingLayerIds = this._getStyleCapabilities().building3dLayerIds || [];
        if (buildingLayerIds.length === 0) return;

        buildingLayerIds.forEach(layerId => {
            if (!this.map.getLayer(layerId) || this._enhancedBuildingLayers.has(layerId)) return;
            try {
                const origOpacity = this.map.getPaintProperty(layerId, 'fill-extrusion-opacity');
                const baseOpacity = typeof origOpacity === 'number' ? origOpacity : 1;
                this._buildingBaseOpacities.set(layerId, baseOpacity);

                this.map.setLayerZoomRange(layerId, 15, 24);
                this.map.setPaintProperty(layerId, 'fill-extrusion-vertical-gradient', true);
                this.map.setPaintProperty(layerId, 'fill-extrusion-opacity-transition', { duration: 0, delay: 0 });

                const origHeight = this.map.getPaintProperty(layerId, 'fill-extrusion-height');
                const rampedHeight = MapRenderer._wrapHeightZoomRamp(origHeight, 6);
                if (rampedHeight !== undefined) {
                    this.map.setPaintProperty(layerId, 'fill-extrusion-height', rampedHeight);
                }

                const origBase = this.map.getPaintProperty(layerId, 'fill-extrusion-base');
                const rampedBase = MapRenderer._wrapHeightZoomRamp(origBase, 0);
                if (rampedBase !== undefined) {
                    this.map.setPaintProperty(layerId, 'fill-extrusion-base', rampedBase);
                }

                this._enhancedBuildingLayers.add(layerId);
            } catch (error) {
                console.warn(`Unable to enhance 3D building layer ${layerId}:`, error);
            }
        });

        try {
            this.map.setLight({
                anchor: 'viewport',
                color: '#ffffff',
                intensity: 0.45,
                position: [1.5, 200, 40]
            });
        } catch (_) {}
    }

    _updateBuildingOpacityForPitch(force = false) {
        if (!this.map || !this.map.getLayer) return;

        const pitch = this.map.getPitch();
        const fade = MapRenderer._buildingPitchFade(pitch);
        const satelliteOn = this.viewState.renderSatelliteView === true;
        const customBuildingsActive = !!this.satelliteBuildingsLayer && !!this.map.getLayer(SatelliteBuildingsLayer.LAYER_ID);

        if (this._tiles3dDeckOverlay && this._tiles3dLayers.length > 0) {
            this._pushTiles3dLayers();
        }

        if (customBuildingsActive) {
            const customOpacity = Math.round(fade * 100) / 100;
            this.satelliteBuildingsLayer.setOpacity(customOpacity);
            this._lastBuildingPitchOpacity = null;
            return;
        }

        const buildingLayerIds = this._getStyleCapabilities().building3dLayerIds || [];
        if (buildingLayerIds.length === 0) return;

        const stateTag = `${satelliteOn ? 'sat' : 'map'}:${Math.round(fade * 100)}`;
        if (!force && this._lastBuildingPitchOpacity === stateTag) return;
        this._lastBuildingPitchOpacity = stateTag;

        buildingLayerIds.forEach(layerId => {
            if (!this.map.getLayer(layerId)) return;
            const baseOpacity = satelliteOn ? 0.55 : (this._buildingBaseOpacities.get(layerId) ?? 1);
            const targetOpacity = Math.round(baseOpacity * fade * 100) / 100;
            try {
                this.map.setPaintProperty(layerId, 'fill-extrusion-opacity', targetOpacity);
            } catch (_) {}
        });
    }

    _removeSatelliteBuildingsLayer() {
        if (typeof SatelliteBuildingsLayer === 'function' && this.map?.getLayer?.(SatelliteBuildingsLayer.LAYER_ID)) {
            try {
                this.map.removeLayer(SatelliteBuildingsLayer.LAYER_ID);
            } catch (_) {}
        }
        this.satelliteBuildingsLayer = null;
    }

    _syncSatelliteBuildingsLayer() {
        if (!this.map || !this.map.getStyle) return;
        const caps = this._getStyleCapabilities();
        const shouldActivate = this.viewState.renderSatelliteRoofs !== false
            && this.viewState.renderSatelliteView === true
            && this.viewState.renderBuildings === true
            && this.viewState.is3d === true
            && typeof SatelliteBuildingsLayer === 'function';

        const buildingLayerIds = caps.building3dLayerIds || [];
        const style = this.map.getStyle();
        const layers = style?.layers || [];

        if (!shouldActivate) {
            this._removeSatelliteBuildingsLayer();
            this._syncNativeBuildingLayerVisibility();
            return;
        }

        const primaryBuildingLayer = layers.find(l => buildingLayerIds.includes(l.id));
        const satelliteLayer = layers.find(l => l.id === caps.satelliteLayerId);
        if (!primaryBuildingLayer || !satelliteLayer) return;

        const buildingSourceId = primaryBuildingLayer.source;
        const buildingSourceLayer = primaryBuildingLayer['source-layer'] || 'building';
        const satelliteSourceId = satelliteLayer.source;

        if (!this.map.getLayer(SatelliteBuildingsLayer.LAYER_ID)) {
            this.satelliteBuildingsLayer = new SatelliteBuildingsLayer({
                buildingSourceId,
                buildingSourceLayer,
                satelliteSourceId
            });
            const beforeId = this.map.getLayer(primaryBuildingLayer.id)
                ? primaryBuildingLayer.id
                : this._getFirstSymbolLayerId();
            if (beforeId && this.map.getLayer(beforeId)) {
                this.map.addLayer(this.satelliteBuildingsLayer, beforeId);
            } else {
                this.map.addLayer(this.satelliteBuildingsLayer);
            }
        }

        if (this.satelliteBuildingsLayer) {
            this.satelliteBuildingsLayer.setSuppressed3dDatasets(this._getReady3dEnhancements());
        }

        this._syncNativeBuildingLayerVisibility();
    }

    /**
     * Single source of truth for native MapLibre fill-extrusion building layers. Coordinates
     * standard 3D buildings, SatelliteBuildingsLayer (rooftops), and regional 3D Tiles models so
     * layers never double-render or z-fight.
     */
    _syncNativeBuildingLayerVisibility() {
        if (!this.map || !this.map.getStyle) return;
        const caps = this._getStyleCapabilities();
        const buildingLayerIds = caps.building3dLayerIds || [];
        if (buildingLayerIds.length === 0) return;

        const style = this.map.getStyle();
        const layers = style?.layers || [];
        const showBuildings = this.viewState.renderBuildings === true && this.viewState.is3d === true;
        const satRoofsActive = !!this.satelliteBuildingsLayer && !!this.map.getLayer(SatelliteBuildingsLayer.LAYER_ID);
        const ready3dDatasets = this._getReady3dEnhancements();

        // Suppress footprints in SatelliteBuildingsLayer only once a regional 3D model has actually
        // streamed and faded in geometry, so buildings never vanish while tiles are loading.
        if (this.satelliteBuildingsLayer) {
            this.satelliteBuildingsLayer.setSuppressed3dDatasets(ready3dDatasets);
        }

        if (!showBuildings) {
            buildingLayerIds.forEach(layerId => {
                if (!this.map.getLayer(layerId)) return;
                this.map.setLayoutProperty(layerId, 'visibility', 'none');
            });
            return;
        }

        if (satRoofsActive) {
            const primaryBuildingLayer = layers.find(l => buildingLayerIds.includes(l.id));
            const buildingSourceId = primaryBuildingLayer?.source;
            const buildingSourceLayer = primaryBuildingLayer?.['source-layer'] || 'building';
            const hasOtherVisibleBuildingLayer = layers.some(l =>
                !buildingLayerIds.includes(l.id)
                && l.source === buildingSourceId
                && l['source-layer'] === buildingSourceLayer
                && l.layout?.visibility !== 'none'
            );

            buildingLayerIds.forEach(layerId => {
                if (!this.map.getLayer(layerId)) return;
                if (hasOtherVisibleBuildingLayer) {
                    this.map.setLayoutProperty(layerId, 'visibility', 'none');
                } else {
                    // Keep vector tiles loaded for querySourceFeatures while hiding extrusions
                    this.map.setLayoutProperty(layerId, 'visibility', 'visible');
                    try {
                        this.map.setPaintProperty(layerId, 'fill-extrusion-opacity', 0);
                    } catch (_) {}
                }
            });
            return;
        }

        // Suppress native fill-extrusion buildings only once a regional 3D model covering the
        // viewport center has actually streamed geometry, avoiding blank flashes or broken fallbacks.
        const center = this.map.getCenter();
        const centerCoveredBy3d = ready3dDatasets.some(ds =>
            this.mapEnhancements?.isInsideCoverage(ds, center.lng, center.lat)
        );

        buildingLayerIds.forEach(layerId => {
            if (!this.map.getLayer(layerId)) return;
            this.map.setLayoutProperty(layerId, 'visibility', centerCoveredBy3d ? 'none' : 'visible');
        });
        if (!centerCoveredBy3d) {
            this._updateBuildingOpacityForPitch(true);
        }
    }

    _getReady3dEnhancements() {
        return this._active3dEnhancements.filter(ds => {
            if (!this._loaded3dEnhancementIds.has(ds.id)) return false;
            const entry = this._tiles3dEntries.get(ds.id);
            if (!entry || !entry.ready || entry.fadeProgress < 0.99) return false;
            const selected = entry.tileset?.selectedTiles;
            return Array.isArray(selected) && selected.some(t => !!(t.content?.gltf || t.content?.attributes));
        });
    }

    // -----------------------------------------------------------------
    // Regional imagery (high-detail orthoimagery) integration
    // -----------------------------------------------------------------

    _enhancementImagerySourceId(datasetId) {
        return `reitti-enh-src-${datasetId}`;
    }

    _enhancementImageryLayerId(datasetId) {
        return `reitti-enh-layer-${datasetId}`;
    }

    _scheduleEnhancementSync(delayMs = 120) {
        if (!this.map || !this.mapEnhancements) return;
        if (this._enhancementTimer) clearTimeout(this._enhancementTimer);
        this._enhancementTimer = setTimeout(() => {
            this._enhancementTimer = null;
            this._syncEnhancementImagery();
            this._syncEnhancementBuildings3d();
        }, delayMs);
    }

    /**
     * Stacks regional orthoimagery raster layers directly above the global satellite layer
     * (underneath roads, buildings, and labels) whenever the viewport intersects a covered region.
     */
    _syncEnhancementImagery() {
        if (!this.map || !this.mapEnhancements) return;
        if (this.viewState.renderSatelliteView !== true) {
            this._removeEnhancementImagery();
            return;
        }
        this.mapEnhancements.ensureLoaded().then(loaded => {
            if (!loaded || !this.map || this.viewState.renderSatelliteView !== true) return;
            const bounds = this.map.getBounds();
            const zoom = this.map.getZoom();
            const bbox = [bounds.getWest(), bounds.getSouth(), bounds.getEast(), bounds.getNorth()];
            const active = this.mapEnhancements.getImageryForBounds(bbox, zoom);
            const activeIds = new Set(active.map(ds => ds.id));

            // Retain already-mounted enhancement imagery sources while the viewport still overlaps
            // their coverage within 4 zoom levels of minZoom so zooming out briefly and back in
            // reuses MapLibre's warm GPU tile cache without re-fetching.
            for (const datasetId of [...this._enhancementImageryLayers.keys()]) {
                if (activeIds.has(datasetId)) continue;
                const ds = this.mapEnhancements.getDataset(datasetId);
                const keepWarm = ds
                    && zoom >= Math.max(0, (ds.minZoom ?? 0) - 4)
                    && this.mapEnhancements._coverageIntersectsBounds(ds, bbox[0], bbox[1], bbox[2], bbox[3]);
                if (!keepWarm) {
                    this._removeEnhancementImageryDataset(datasetId);
                }
            }

            // Ascending priority order so higher-priority datasets render on top.
            active.forEach(dataset => {
                this._ensureEnhancementImageryDataset(dataset);
            });

            // When the entire viewport (center + all 4 corners) is covered by an active regional
            // orthoimagery dataset, hide the base global satellite layer so MapLibre stops fetching
            // and compositing ArcGIS tiles underneath (eliminating double-layer ghosting and halving
            // HTTP requests). Automatically restore it near borders or below minZoom.
            const [west, south, east, north] = bbox;
            const center = this.map.getCenter();
            const fullyCovered = active.some(ds =>
                this.mapEnhancements.isInsideCoverage(ds, center.lng, center.lat)
                && this.mapEnhancements.isInsideCoverage(ds, west, south)
                && this.mapEnhancements.isInsideCoverage(ds, east, south)
                && this.mapEnhancements.isInsideCoverage(ds, east, north)
                && this.mapEnhancements.isInsideCoverage(ds, west, north)
            );
            this._setBaseSatelliteVisibility(!fullyCovered);
        }).catch(err => {
            console.warn('Enhancement imagery sync failed', err);
        });
    }

    _setBaseSatelliteVisibility(visible) {
        const satelliteLayerId = this._getStyleCapabilities().satelliteLayerId;
        if (!satelliteLayerId || !this.map?.getLayer?.(satelliteLayerId)) return;
        const targetVis = (visible && this.viewState.renderSatelliteView === true) ? 'visible' : 'none';
        try {
            if (this.map.getLayoutProperty(satelliteLayerId, 'visibility') !== targetVis) {
                this.map.setLayoutProperty(satelliteLayerId, 'visibility', targetVis);
            }
        } catch (_) {}
    }

    _getEnhancementImageryBeforeId() {
        const layers = this.map?.getStyle?.()?.layers || [];
        const satelliteLayerId = this._getStyleCapabilities().satelliteLayerId;
        if (satelliteLayerId) {
            const satIdx = layers.findIndex(l => l.id === satelliteLayerId);
            if (satIdx >= 0) {
                for (let i = satIdx + 1; i < layers.length; i++) {
                    if (!layers[i].id.startsWith('reitti-enh-layer-')) {
                        return layers[i].id;
                    }
                }
            }
        }
        return this._getFirstSymbolLayerId();
    }

    _ensureEnhancementImageryDataset(dataset) {
        const sourceId = this._enhancementImagerySourceId(dataset.id);
        const layerId = this._enhancementImageryLayerId(dataset.id);
        if (this._enhancementImageryLayers.has(dataset.id)) {
            if (!this.map.getLayer(layerId)) this._addEnhancementImageryLayer(dataset);
            return;
        }
        if (!this.map.getSource(sourceId)) {
            const source = {
                type: 'raster',
                tiles: [dataset.url],
                tileSize: dataset.tileSize || 256,
                minzoom: dataset.minZoom ?? 0,
                maxzoom: dataset.maxZoom ?? 22,
                bounds: dataset.bbox,
                attribution: dataset.attribution || undefined
            };
            try {
                this.map.addSource(sourceId, source);
            } catch (e) {
                console.warn('Unable to add enhancement imagery source', dataset.id, e);
                return;
            }
        }
        this._enhancementImageryLayers.set(dataset.id, { sourceId, layerId });
        this._addEnhancementImageryLayer(dataset);
    }

    _addEnhancementImageryLayer(dataset) {
        const layerId = this._enhancementImageryLayerId(dataset.id);
        if (this.map.getLayer(layerId)) return;
        const sourceId = this._enhancementImagerySourceId(dataset.id);
        const before = this._getEnhancementImageryBeforeId();
        const layer = {
            id: layerId,
            type: 'raster',
            source: sourceId,
            paint: {
                'raster-fade-duration': 0
            }
        };
        try {
            if (before && this.map.getLayer(before)) {
                this.map.addLayer(layer, before);
            } else {
                this.map.addLayer(layer);
            }
        } catch (e) {
            console.warn('Unable to add enhancement imagery layer', dataset.id, e);
        }
    }

    _removeEnhancementImageryDataset(datasetId) {
        const entry = this._enhancementImageryLayers.get(datasetId);
        if (!entry) return;
        try {
            if (this.map?.getLayer?.(entry.layerId)) this.map.removeLayer(entry.layerId);
            if (this.map?.getSource?.(entry.sourceId)) this.map.removeSource(entry.sourceId);
        } catch (_) {}
        this._enhancementImageryLayers.delete(datasetId);
    }

    _removeEnhancementImagery() {
        for (const datasetId of [...this._enhancementImageryLayers.keys()]) {
            this._removeEnhancementImageryDataset(datasetId);
        }
        this._setBaseSatelliteVisibility(true);
    }

    // -----------------------------------------------------------------
    // Regional 3D city models (3D Tiles) integration
    // -----------------------------------------------------------------

    static _parseCssColorToRgb(color, fallback = [214, 214, 214]) {
        if (typeof color !== 'string') return fallback;
        const rgbMatch = color.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i);
        if (rgbMatch) {
            return [Number(rgbMatch[1]), Number(rgbMatch[2]), Number(rgbMatch[3])];
        }
        const hexMatch = color.trim().match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
        if (hexMatch) {
            const hex = hexMatch[1];
            if (hex.length === 3) {
                return [
                    parseInt(hex[0] + hex[0], 16),
                    parseInt(hex[1] + hex[1], 16),
                    parseInt(hex[2] + hex[2], 16)
                ];
            }
            return [
                parseInt(hex.slice(0, 2), 16),
                parseInt(hex.slice(2, 4), 16),
                parseInt(hex.slice(4, 6), 16)
            ];
        }
        return fallback;
    }

    _getStyleBuildingColorRgb() {
        const buildingLayerIds = this._getStyleCapabilities().building3dLayerIds || [];
        for (const layerId of buildingLayerIds) {
            if (!this.map?.getLayer?.(layerId)) continue;
            try {
                const color = this.map.getPaintProperty(layerId, 'fill-extrusion-color');
                if (typeof color === 'string') {
                    return MapRenderer._parseCssColorToRgb(color);
                }
            } catch (_) {}
        }
        return [214, 214, 214];
    }

    _createTiles3dLightingEffects(satellite = false) {
        if (typeof deck === 'undefined' || !deck.LightingEffect || !deck.AmbientLight) return [];
        // glTF PBR divides diffuse albedo by PI and linearizes sRGB. In vector map mode, calibrate
        // ambient + a single directional sun (matching MapLibre's viewport light at polar ~40deg)
        // so roofs (~228), sunlit walls (~218), and shaded walls (~122) match native fill-extrusion
        // 1:1 and scale automatically with any light or dark style's fill-extrusion-color.
        if (!satellite) {
            const lights = {
                ambient: new deck.AmbientLight({ color: [255, 255, 255], intensity: 1.0 })
            };
            if (deck.DirectionalLight) {
                lights.sun = new deck.DirectionalLight({
                    color: [255, 255, 255],
                    intensity: 4.1,
                    direction: [-0.45, -0.50, 0.74]
                });
            }
            return [new deck.LightingEffect(lights)];
        }
        const lights = {
            ambient: new deck.AmbientLight({ color: [255, 255, 255], intensity: 1.35 })
        };
        if (deck.DirectionalLight) {
            lights.sun = new deck.DirectionalLight({
                color: [255, 250, 240],
                intensity: 1.85,
                direction: [-0.45, -0.50, 0.74]
            });
            lights.fill = new deck.DirectionalLight({
                color: [195, 212, 238],
                intensity: 0.45,
                direction: [0.6, 0.4, 0.7]
            });
        }
        return [new deck.LightingEffect(lights)];
    }

    _getTiles3dBeforeId() {
        const layers = this.map?.getStyle?.()?.layers || [];
        const buildingLayerIds = this._getStyleCapabilities().building3dLayerIds || [];
        // Insert immediately AFTER the last native building-3d layer (before the next always-visible
        // layer such as place-other) so z-order matches native fill-extrusion identically without
        // anchoring to a layer whose visibility gets toggled off.
        for (let i = buildingLayerIds.length - 1; i >= 0; i--) {
            const idx = layers.findIndex(l => l.id === buildingLayerIds[i]);
            if (idx >= 0 && idx + 1 < layers.length && this.map.getLayer(layers[idx + 1].id)) {
                return layers[idx + 1].id;
            }
        }
        return this._getFirstSymbolLayerId();
    }

    _getTileGroundElevation(tileHeader) {
        const region = tileHeader?.header?.boundingVolume?.region;
        if (Array.isArray(region) && region.length >= 6 && Number.isFinite(region[4])) {
            return region[4];
        }
        const minH = tileHeader?.boundingVolume?.minimumHeight;
        if (Number.isFinite(minH)) {
            return minH;
        }
        return null;
    }

    _apply3dTileVerticalAlignment(tileHeader, dataset) {
        const content = tileHeader?.content;
        const origin = content?.cartographicOrigin;
        if (!origin || origin.length < 3) return;

        let origZ = this._orig3dOriginZ.get(tileHeader);
        if (origZ === undefined) {
            origZ = origin[2];
            this._orig3dOriginZ.set(tileHeader, origZ);
        }

        const hasTerrain = !!this.map?.getTerrain();
        const offset = Number(dataset.vertical?.heightOffsetMeters) || 0;
        let targetZ;
        if (hasTerrain) {
            targetZ = origZ + offset;
        } else {
            // Flat map plane sits at z = 0; shift the tile down by its minimum ground elevation
            // so buildings sit flush on the map instead of floating at altitude.
            const groundElev = this._getTileGroundElevation(tileHeader);
            targetZ = Number.isFinite(groundElev) ? (origZ - groundElev) : (origZ + offset);
        }

        if (Math.abs(origin[2] - targetZ) > 0.01) {
            try {
                origin[2] = targetZ;
            } catch (_) {
                try {
                    content.cartographicOrigin = [origin[0], origin[1], targetZ];
                } catch (_) {}
            }
        }
    }

    static _mat4Multiply(a, b) {
        const out = new Float64Array(16);
        for (let col = 0; col < 4; col++) {
            const b0 = b[col * 4], b1 = b[col * 4 + 1], b2 = b[col * 4 + 2], b3 = b[col * 4 + 3];
            out[col * 4]     = a[0] * b0 + a[4] * b1 + a[8]  * b2 + a[12] * b3;
            out[col * 4 + 1] = a[1] * b0 + a[5] * b1 + a[9]  * b2 + a[13] * b3;
            out[col * 4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3;
            out[col * 4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3;
        }
        return out;
    }

    static _nodeLocalMatrix(node) {
        if (node?.matrix && node.matrix.length === 16) {
            return Float64Array.from(node.matrix);
        }
        const t = node?.translation || [0, 0, 0];
        const q = node?.rotation || [0, 0, 0, 1];
        const s = node?.scale || [1, 1, 1];
        const x = q[0], y = q[1], z = q[2], w = q[3];
        const x2 = x + x, y2 = y + y, z2 = z + z;
        const xx = x * x2, xy = x * y2, xz = x * z2;
        const yy = y * y2, yz = y * z2, zz = z * z2;
        const wx = w * x2, wy = w * y2, wz = w * z2;
        const sx = s[0], sy = s[1], sz = s[2];
        const m = new Float64Array(16);
        m[0] = (1 - (yy + zz)) * sx; m[1] = (xy + wz) * sx;       m[2] = (xz - wy) * sx;       m[3] = 0;
        m[4] = (xy - wz) * sy;       m[5] = (1 - (xx + zz)) * sy; m[6] = (yz + wx) * sy;       m[7] = 0;
        m[8] = (xz + wy) * sz;       m[9] = (yz - wx) * sz;       m[10] = (1 - (xx + yy)) * sz; m[11] = 0;
        m[12] = t[0];                m[13] = t[1];                m[14] = t[2];                m[15] = 1;
        return m;
    }

    async _resolveActiveSatelliteTemplate() {
        if (this.satelliteBuildingsLayer?.satTileTemplate) {
            return this.satelliteBuildingsLayer.satTileTemplate;
        }
        if (this._resolvedSatTemplate) {
            return this._resolvedSatTemplate;
        }
        if (this._resolvedSatTemplatePromise) {
            return this._resolvedSatTemplatePromise;
        }
        const satLayerId = this._getStyleCapabilities().satelliteLayerId;
        const style = this.map?.getStyle?.();
        const satLayer = style?.layers?.find(l => l.id === satLayerId);
        const sourceDef = satLayer ? style?.sources?.[satLayer.source] : null;
        if (!sourceDef) return null;
        if (Array.isArray(sourceDef.tiles) && sourceDef.tiles.length > 0) {
            this._resolvedSatTemplate = sourceDef.tiles[0];
            return this._resolvedSatTemplate;
        }
        if (sourceDef.url) {
            this._resolvedSatTemplatePromise = fetch(sourceDef.url, { credentials: 'same-origin' })
                .then(r => r.ok ? r.json() : null)
                .then(tj => {
                    const tpl = Array.isArray(tj?.tiles) && tj.tiles.length > 0 ? tj.tiles[0] : null;
                    if (tpl) this._resolvedSatTemplate = tpl;
                    return tpl;
                })
                .catch(() => null)
                .finally(() => { this._resolvedSatTemplatePromise = null; });
            return this._resolvedSatTemplatePromise;
        }
        return null;
    }

    async _fetchAerialTileImage(z, x, y) {
        const candidates = [];
        if (this.mapEnhancements?.hasLoaded?.()) {
            for (const ds of this.mapEnhancements.getImageryForTile(z, x, y)) {
                if (ds?.url) candidates.push(ds.url);
            }
        }
        const globalTpl = await this._resolveActiveSatelliteTemplate();
        if (globalTpl) candidates.push(globalTpl);
        if (candidates.length === 0) return null;

        const expand = (tpl) => tpl
            .replace(/\{z\}/gi, String(z))
            .replace(/\{x\}/gi, String(x))
            .replace(/\{y\}/gi, String(y))
            .replace(/\{s\}/gi, ['a', 'b', 'c'][(x + y) % 3]);

        const cacheKey = `${candidates[0]}|${z}/${x}/${y}`;
        if (this._tiles3dAerialCache.has(cacheKey)) {
            return this._tiles3dAerialCache.get(cacheKey);
        }

        const promise = (async () => {
            for (const tpl of candidates) {
                try {
                    const resp = await fetch(expand(tpl), { mode: 'cors' });
                    if (!resp.ok) continue;
                    const blob = await resp.blob();
                    return await createImageBitmap(blob);
                } catch (_) {
                    // try next fallback source
                }
            }
            return null;
        })();

        // Bound cache size so memory stays modest across long sessions
        if (this._tiles3dAerialCache.size > 320) {
            const oldestKey = this._tiles3dAerialCache.keys().next().value;
            this._tiles3dAerialCache.delete(oldestKey);
        }
        this._tiles3dAerialCache.set(cacheKey, promise);
        return promise;
    }

    _scheduleTiles3dSkinRefresh() {
        if (this._tiles3dSkinRefreshTimer) return;
        this._tiles3dSkinRefreshTimer = setTimeout(() => {
            this._tiles3dSkinRefreshTimer = null;
            this._tiles3dSkinVersion++;
            this._pushTiles3dLayers();
            this.map?.triggerRepaint();
        }, 120);
    }

    /**
     * Prepares an untextured LoD2/LoD3 3D tile for real-life aerial roof skinning in satellite
     * mode (and clean architectural gray in vector map mode). Splits roof vs. wall triangles via
     * world-space normals, computes top-down Web Mercator TEXCOORD_0 UVs, and asynchronously
     * composites the active regional/global aerial orthophoto onto the roof texture canvas.
     */
    _ensure3dTileRoofSkin(tileHeader, dataset) {
        if (dataset.appearance !== 'untextured') return null;
        let state = this._tileSkinState.get(tileHeader);
        if (state) return state;

        const content = tileHeader?.content;
        const gltf = content?.gltf;
        const origin = content?.cartographicOrigin;
        if (!gltf || !Array.isArray(gltf.meshes) || !origin || origin.length < 2) return null;

        const modelMatrix = content.modelMatrix && content.modelMatrix.length === 16
            ? Float64Array.from(content.modelMatrix)
            : Float64Array.from([1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]);

        // Collect (mesh, combinedMatrix) pairs by walking the scene graph
        const meshTransforms = new Map();
        const walk = (node, parentMat) => {
            if (!node) return;
            const localMat = MapRenderer._nodeLocalMatrix(node);
            const worldMat = MapRenderer._mat4Multiply(parentMat, localMat);
            if (node.mesh && typeof node.mesh === 'object' && !meshTransforms.has(node.mesh)) {
                meshTransforms.set(node.mesh, worldMat);
            }
            if (Array.isArray(node.children)) {
                for (const child of node.children) {
                    walk(child, worldMat);
                }
            }
        };
        const rootNodes = gltf.scenes?.[0]?.nodes || gltf.nodes || [];
        for (const rn of rootNodes) {
            walk(rn, modelMatrix);
        }

        const originLng = origin[0];
        const originLat = origin[1];
        const cosLat = Math.max(0.01, Math.cos((originLat * Math.PI) / 180));
        const metersPerDegLat = 111319.49;
        const metersPerDegLng = metersPerDegLat * cosLat;

        // Pass 1: find lng/lat bounds of all vertices in this tile
        let minLng = Infinity, maxLng = -Infinity, minLat = Infinity, maxLat = -Infinity;
        for (const [mesh, mat] of meshTransforms.entries()) {
            for (const prim of mesh.primitives || []) {
                const pos = prim?.attributes?.POSITION?.value;
                if (!pos || pos.length < 3) continue;
                for (let i = 0; i < pos.length; i += 3) {
                    const vx = pos[i], vy = pos[i + 1], vz = pos[i + 2];
                    const eastM = mat[0] * vx + mat[4] * vy + mat[8] * vz + mat[12];
                    const northM = mat[1] * vx + mat[5] * vy + mat[9] * vz + mat[13];
                    const lng = originLng + eastM / metersPerDegLng;
                    const lat = originLat + northM / metersPerDegLat;
                    if (lng < minLng) minLng = lng;
                    if (lng > maxLng) maxLng = lng;
                    if (lat < minLat) minLat = lat;
                    if (lat > maxLat) maxLat = lat;
                }
            }
        }
        if (!Number.isFinite(minLng) || !Number.isFinite(minLat)) return null;

        // Choose aerial tile zoom: when high-res regional orthoimagery covers this tile (e.g.
        // Swissimage z19, Berlin z20), target up to z19 (max 4x4 = 1024px canvas) so 3D roofs match
        // the crisp ground imagery instead of downgrading to z17.
        const lngLatToTile = (lng, lat, z) => {
            const n = 2 ** z;
            const x = ((lng + 180) / 360) * n;
            const latRad = Math.max(-85.05112878, Math.min(85.05112878, lat)) * (Math.PI / 180);
            const y = (0.5 - Math.log(Math.tan(Math.PI / 4 + latRad / 2)) / (2 * Math.PI)) * n;
            return [x, y];
        };
        const regionalImagery = this.mapEnhancements?.hasLoaded?.()
            ? this.mapEnhancements.getImageryForBounds([minLng, minLat, maxLng, maxLat], 18)
            : [];
        const topRegional = regionalImagery.length > 0 ? regionalImagery[regionalImagery.length - 1] : null;
        const maxStartZ = topRegional ? Math.min(19, topRegional.maxZoom ?? 19) : 18;
        const maxSpan = topRegional ? 4 : 3;
        let satZ = maxStartZ;
        let tx0 = 0, ty0 = 0, tx1 = 0, ty1 = 0;
        for (; satZ >= 13; satZ--) {
            const [aX, aY] = lngLatToTile(minLng, maxLat, satZ);
            const [bX, bY] = lngLatToTile(maxLng, minLat, satZ);
            tx0 = Math.floor(aX);
            ty0 = Math.floor(aY);
            tx1 = Math.floor(bX);
            ty1 = Math.floor(bY);
            if ((tx1 - tx0 + 1) <= maxSpan && (ty1 - ty0 + 1) <= maxSpan) break;
        }
        const spanX = Math.max(1, tx1 - tx0 + 1);
        const spanY = Math.max(1, ty1 - ty0 + 1);

        // Create roof texture canvas (pre-filled with natural roof slate tone until aerial tiles draw)
        const subPx = 256;
        const canvas = document.createElement('canvas');
        canvas.width = spanX * subPx;
        canvas.height = spanY * subPx;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = '#7e7c78';
        ctx.fillRect(0, 0, canvas.width, canvas.height);

        const roofTextureObj = {
            id: `reitti-roof-tex-${tileHeader.id}`,
            texture: {
                id: `reitti-roof-tex-${tileHeader.id}`,
                source: { image: canvas },
                sampler: { wrapS: 33071, wrapT: 33071, magFilter: 9729, minFilter: 9987 }
            }
        };
        const roofMat = {
            id: `reitti-roof-mat-${tileHeader.id}`,
            name: 'reitti-roof',
            doubleSided: true,
            pbrMetallicRoughness: {
                baseColorFactor: [1, 1, 1, 1],
                baseColorTexture: roofTextureObj,
                metallicFactor: 0.0,
                roughnessFactor: 0.9
            },
            unlit: false
        };
        const wallMat = {
            id: `reitti-wall-mat-${tileHeader.id}`,
            name: 'reitti-wall',
            doubleSided: true,
            pbrMetallicRoughness: {
                baseColorFactor: [0.65, 0.63, 0.60, 1.0],
                metallicFactor: 0.0,
                roughnessFactor: 0.94
            },
            unlit: false
        };

        // Pass 2: compute planar top-down TEXCOORD_0 UVs and split roof vs. wall primitives
        for (const [mesh, mat] of meshTransforms.entries()) {
            const newPrimitives = [];
            for (const prim of mesh.primitives || []) {
                const posAccessor = prim?.attributes?.POSITION;
                const pos = posAccessor?.value;
                if (!pos || pos.length < 9) {
                    newPrimitives.push(prim);
                    continue;
                }
                const vertCount = pos.length / 3;
                const uvs = new Float32Array(vertCount * 2);
                for (let i = 0; i < vertCount; i++) {
                    const vx = pos[i * 3], vy = pos[i * 3 + 1], vz = pos[i * 3 + 2];
                    const eastM = mat[0] * vx + mat[4] * vy + mat[8] * vz + mat[12];
                    const northM = mat[1] * vx + mat[5] * vy + mat[9] * vz + mat[13];
                    const lng = originLng + eastM / metersPerDegLng;
                    const lat = originLat + northM / metersPerDegLat;
                    const [ftx, fty] = lngLatToTile(lng, lat, satZ);
                    uvs[i * 2] = Math.max(0.001, Math.min(0.999, (ftx - tx0) / spanX));
                    uvs[i * 2 + 1] = Math.max(0.001, Math.min(0.999, (fty - ty0) / spanY));
                }
                const uvAccessor = {
                    value: uvs,
                    size: 2,
                    components: 2,
                    componentType: 5126,
                    type: 'VEC2',
                    count: vertCount,
                    normalized: false
                };
                const attrs = { ...prim.attributes, TEXCOORD_0: uvAccessor };

                // Classify triangles into roof (upward normal z > 0.35) vs. wall (z <= 0.35)
                const normVal = prim.attributes?.NORMAL?.value;
                const idxVal = prim.indices?.value;
                const triCount = idxVal ? Math.floor(idxVal.length / 3) : Math.floor(vertCount / 3);
                const roofIdx = [];
                const wallIdx = [];

                for (let t = 0; t < triCount; t++) {
                    const i0 = idxVal ? idxVal[t * 3] : t * 3;
                    const i1 = idxVal ? idxVal[t * 3 + 1] : t * 3 + 1;
                    const i2 = idxVal ? idxVal[t * 3 + 2] : t * 3 + 2;

                    let upDot = 0;
                    if (normVal && normVal.length >= (Math.max(i0, i1, i2) + 1) * 3) {
                        const nx = normVal[i0 * 3] + normVal[i1 * 3] + normVal[i2 * 3];
                        const ny = normVal[i0 * 3 + 1] + normVal[i1 * 3 + 1] + normVal[i2 * 3 + 1];
                        const nz = normVal[i0 * 3 + 2] + normVal[i1 * 3 + 2] + normVal[i2 * 3 + 2];
                        const wnx = mat[0] * nx + mat[4] * ny + mat[8] * nz;
                        const wny = mat[1] * nx + mat[5] * ny + mat[9] * nz;
                        const wnz = mat[2] * nx + mat[6] * ny + mat[10] * nz;
                        const len = Math.hypot(wnx, wny, wnz) || 1;
                        upDot = wnz / len;
                    } else {
                        // Compute geometric face normal in world ENU
                        const ax = pos[i0 * 3], ay = pos[i0 * 3 + 1], az = pos[i0 * 3 + 2];
                        const bx = pos[i1 * 3], by = pos[i1 * 3 + 1], bz = pos[i1 * 3 + 2];
                        const cx = pos[i2 * 3], cy = pos[i2 * 3 + 1], cz = pos[i2 * 3 + 2];
                        const e1x = bx - ax, e1y = by - ay, e1z = bz - az;
                        const e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
                        const nx = e1y * e2z - e1z * e2y;
                        const ny = e1z * e2x - e1x * e2z;
                        const nz = e1x * e2y - e1y * e2x;
                        const wnx = mat[0] * nx + mat[4] * ny + mat[8] * nz;
                        const wny = mat[1] * nx + mat[5] * ny + mat[9] * nz;
                        const wnz = mat[2] * nx + mat[6] * ny + mat[10] * nz;
                        const len = Math.hypot(wnx, wny, wnz) || 1;
                        upDot = Math.abs(wnz / len);
                    }

                    if (upDot > 0.35) {
                        roofIdx.push(i0, i1, i2);
                    } else {
                        wallIdx.push(i0, i1, i2);
                    }
                }

                const makeIdxAccessor = (arr) => ({
                    value: vertCount > 65535 ? new Uint32Array(arr) : new Uint16Array(arr),
                    componentType: vertCount > 65535 ? 5125 : 5123,
                    type: 'SCALAR',
                    count: arr.length
                });

                if (roofIdx.length > 0 && wallIdx.length > 0) {
                    newPrimitives.push({ ...prim, attributes: attrs, indices: makeIdxAccessor(roofIdx), material: roofMat });
                    newPrimitives.push({ ...prim, attributes: attrs, indices: makeIdxAccessor(wallIdx), material: wallMat });
                } else if (roofIdx.length > 0) {
                    newPrimitives.push({ ...prim, attributes: attrs, material: roofMat });
                } else {
                    newPrimitives.push({ ...prim, attributes: attrs, material: wallMat });
                }
            }
            mesh.primitives = newPrimitives;
        }

        gltf.materials = [roofMat, wallMat];

        state = {
            roofMat,
            wallMat,
            roofTextureObj,
            canvas,
            ctx,
            satZ,
            tx0,
            ty0,
            spanX,
            spanY,
            subPx,
            aerialRequested: false,
            aerialLoaded: false,
            avgWallRgb: [0.65, 0.63, 0.60]
        };
        this._tileSkinState.set(tileHeader, state);
        return state;
    }

    _load3dTileAerialTexture(tileHeader, state) {
        if (!state || state.aerialRequested) return;
        state.aerialRequested = true;

        const applyCanvasUpdate = () => {
            if (!this.map || !tileHeader?.content?.gltf) return;
            try {
                const small = state.ctx.getImageData(0, 0, state.canvas.width, state.canvas.height).data;
                let sr = 0, sg = 0, sb = 0, n = 0;
                const stride = Math.max(4, Math.floor(small.length / 1024)) * 4;
                for (let i = 0; i < small.length; i += stride) {
                    sr += small[i]; sg += small[i + 1]; sb += small[i + 2]; n++;
                }
                if (n > 0) {
                    const ar = sr / (n * 255), ag = sg / (n * 255), ab = sb / (n * 255);
                    state.avgWallRgb = [
                        0.65 * 0.74 + Math.min(0.76, ar * 0.95 + 0.12) * 0.26,
                        0.63 * 0.74 + Math.min(0.74, ag * 0.95 + 0.12) * 0.26,
                        0.60 * 0.74 + Math.min(0.72, ab * 0.95 + 0.12) * 0.26
                    ];
                }
            } catch (_) {}

            state.aerialLoaded = true;
            if (this.viewState.renderSatelliteView === true && this.viewState.renderSatelliteRoofs !== false) {
                const texId = `${state.roofTextureObj.id}-v${Date.now()}`;
                state.roofTextureObj = {
                    id: texId,
                    texture: {
                        id: texId,
                        source: { image: state.canvas },
                        sampler: { wrapS: 33071, wrapT: 33071, magFilter: 9729, minFilter: 9987 }
                    }
                };
                state.roofMat.pbrMetallicRoughness.baseColorTexture = state.roofTextureObj;
                state.roofMat.pbrMetallicRoughness.baseColorFactor = [1, 1, 1, 1];
                state.wallMat.pbrMetallicRoughness.baseColorFactor = [...state.avgWallRgb, 1.0];
                try {
                    tileHeader.content.gltf = { ...tileHeader.content.gltf };
                } catch (_) {}
                this._scheduleTiles3dSkinRefresh();
                for (const entry of this._tiles3dEntries.values()) {
                    if (!entry.ready) this._check3dEntryReady(entry);
                }
            }
        };

        const jobs = [];
        for (let dy = 0; dy < state.spanY; dy++) {
            for (let dx = 0; dx < state.spanX; dx++) {
                const tx = state.tx0 + dx;
                const ty = state.ty0 + dy;
                jobs.push(
                    this._fetchAerialTileImage(state.satZ, tx, ty)
                        .then(bitmap => {
                            if (!bitmap) return false;
                            try {
                                state.ctx.drawImage(bitmap, dx * state.subPx, dy * state.subPx, state.subPx, state.subPx);
                                return true;
                            } catch (_) {
                                return false;
                            }
                        })
                        .catch(() => false)
                );
            }
        }
        // Upload the composited roof canvas to GPU once per 3D tile (instead of once per sub-tile)
        // to eliminate redundant deck.gl scenegraph rebuilds while streaming.
        Promise.all(jobs).then(results => {
            if (results.some(Boolean)) {
                applyCanvasUpdate();
            }
        });
    }

    _apply3dTileMaterials(tileHeader, dataset, satellite, grayRgb) {
        const gltf = tileHeader?.content?.gltf;
        if (!gltf || !Array.isArray(gltf.materials)) return;

        const useSatelliteRoofs = satellite && this.viewState.renderSatelliteRoofs !== false;

        // Untextured LoD2/LoD3 datasets get real-life aerial photo roof skinning lazily when
        // satellite roofs are enabled. Otherwise, skip vertex UV/triangle splitting for fast
        // loading and shade directly with the map style's fill-extrusion-color.
        if (dataset.appearance === 'untextured' && (useSatelliteRoofs || this._tileSkinState.has(tileHeader))) {
            const state = useSatelliteRoofs
                ? this._ensure3dTileRoofSkin(tileHeader, dataset)
                : this._tileSkinState.get(tileHeader);
            if (state) {
                const r = grayRgb[0] / 255;
                const g = grayRgb[1] / 255;
                const b = grayRgb[2] / 255;
                if (useSatelliteRoofs) {
                    state.roofMat.pbrMetallicRoughness.baseColorTexture = state.roofTextureObj;
                    state.roofMat.pbrMetallicRoughness.baseColorFactor = [1, 1, 1, 1];
                    state.roofMat.pbrMetallicRoughness.roughnessFactor = 0.90;
                    state.wallMat.pbrMetallicRoughness.baseColorFactor = [...state.avgWallRgb, 1.0];
                    state.wallMat.pbrMetallicRoughness.roughnessFactor = 0.92;
                    this._load3dTileAerialTexture(tileHeader, state);
                } else {
                    delete state.roofMat.pbrMetallicRoughness.baseColorTexture;
                    state.roofMat.pbrMetallicRoughness.baseColorFactor = [r, g, b, 1.0];
                    state.roofMat.pbrMetallicRoughness.roughnessFactor = 0.92;
                    state.wallMat.pbrMetallicRoughness.baseColorFactor = [r, g, b, 1.0];
                    state.wallMat.pbrMetallicRoughness.roughnessFactor = 0.92;
                }
                tileHeader.content.gltf = { ...gltf };
                return;
            }
        }

        // Textured photogrammetry meshes (or untextured datasets without roof skinning):
        const untexturedMap = !useSatelliteRoofs;
        const r = grayRgb[0] / 255;
        const g = grayRgb[1] / 255;
        const b = grayRgb[2] / 255;

        for (const mat of gltf.materials) {
            if (!mat || typeof mat !== 'object') continue;
            let orig = this._orig3dMaterials.get(mat);
            if (!orig) {
                const pbr = mat.pbrMetallicRoughness || {};
                orig = {
                    baseColorFactor: pbr.baseColorFactor ? [...pbr.baseColorFactor] : null,
                    baseColorTexture: pbr.baseColorTexture || null,
                    metallicFactor: pbr.metallicFactor,
                    roughnessFactor: pbr.roughnessFactor,
                    metallicRoughnessTexture: pbr.metallicRoughnessTexture || null,
                    emissiveTexture: mat.emissiveTexture || null,
                    emissiveFactor: mat.emissiveFactor ? [...mat.emissiveFactor] : null,
                    normalTexture: mat.normalTexture || null,
                    unlit: mat.unlit
                };
                this._orig3dMaterials.set(mat, orig);
            }
            try {
                if (!mat.pbrMetallicRoughness) mat.pbrMetallicRoughness = {};
                const pbr = mat.pbrMetallicRoughness;
                if (untexturedMap) {
                    pbr.baseColorFactor = [r, g, b, 1.0];
                    delete pbr.baseColorTexture;
                    delete pbr.metallicRoughnessTexture;
                    pbr.metallicFactor = 0.0;
                    pbr.roughnessFactor = 0.92;
                    delete mat.emissiveTexture;
                    delete mat.normalTexture;
                    mat.emissiveFactor = [0, 0, 0];
                    mat.unlit = false;
                } else {
                    if (orig.baseColorFactor) pbr.baseColorFactor = [...orig.baseColorFactor];
                    else delete pbr.baseColorFactor;
                    if (orig.baseColorTexture) pbr.baseColorTexture = orig.baseColorTexture;
                    else delete pbr.baseColorTexture;
                    if (orig.metallicRoughnessTexture) pbr.metallicRoughnessTexture = orig.metallicRoughnessTexture;
                    else delete pbr.metallicRoughnessTexture;
                    pbr.metallicFactor = orig.metallicFactor;
                    pbr.roughnessFactor = orig.roughnessFactor;
                    if (orig.emissiveTexture) mat.emissiveTexture = orig.emissiveTexture;
                    else delete mat.emissiveTexture;
                    if (orig.emissiveFactor) mat.emissiveFactor = [...orig.emissiveFactor];
                    else delete mat.emissiveFactor;
                    if (orig.normalTexture) mat.normalTexture = orig.normalTexture;
                    else delete mat.normalTexture;
                    mat.unlit = orig.unlit;
                }
            } catch (_) {
                // Frozen glTF materials still receive ScenegraphLayer getColor
            }
        }
    }

    _reapplyAllLoaded3dTiles() {
        const satellite = this.viewState.renderSatelliteView === true;
        const grayRgb = this._getStyleBuildingColorRgb();
        for (const entry of this._tiles3dEntries.values()) {
            const tiles = entry.tileset?.tiles;
            if (!Array.isArray(tiles)) continue;
            for (const tileHeader of tiles) {
                if (!tileHeader?.content) continue;
                this._apply3dTileVerticalAlignment(tileHeader, entry.dataset);
                this._apply3dTileMaterials(tileHeader, entry.dataset, satellite, grayRgb);
            }
        }
        this._tiles3dSkinVersion++;
        this._pushTiles3dLayers();
        this.map?.triggerRepaint();
    }

    _check3dEntryReady(entry) {
        if (!entry || entry.ready) return;
        const ts = entry.tileset;
        const selected = ts?.selectedTiles;
        const needsAerial = this.viewState.renderSatelliteView === true
            && this.viewState.renderSatelliteRoofs !== false
            && entry.dataset.appearance === 'untextured';
        let shouldStartFade = false;
        let hasAnyGeometryInView = false;
        if (Array.isArray(selected) && selected.length > 0) {
            const loadedTiles = selected.filter(t => !!(t.content?.gltf || t.content?.attributes));
            const loaded = loadedTiles.length;
            hasAnyGeometryInView = loaded > 0;
            const geomReady = loaded >= selected.length || (loaded >= 4 && loaded / selected.length >= 0.75);
            if (geomReady) {
                if (!needsAerial) {
                    shouldStartFade = true;
                } else {
                    const skinned = loadedTiles.filter(t => this._tileSkinState.get(t)?.aerialLoaded).length;
                    if (skinned >= Math.max(1, Math.ceil(loaded * 0.75))) {
                        shouldStartFade = true;
                    }
                }
            }
        }
        if (shouldStartFade) {
            this._promote3dEntryReady(entry);
        } else if (hasAnyGeometryInView && !entry.graceTimer) {
            // Only start grace timer once at least one tile in the active viewport has geometry
            entry.graceTimer = setTimeout(() => {
                entry.graceTimer = null;
                if (!this._tiles3dEntries.has(entry.dataset.id)) return;
                const selNow = entry.tileset?.selectedTiles || [];
                if (selNow.some(t => !!(t.content?.gltf || t.content?.attributes))) {
                    this._promote3dEntryReady(entry);
                }
            }, needsAerial ? 1400 : 650);
        }
    }

    _promote3dEntryReady(entry) {
        if (!entry || entry.ready) return;
        if (entry.graceTimer) {
            clearTimeout(entry.graceTimer);
            entry.graceTimer = null;
        }
        entry.ready = true;
        entry.fadeStartTime = performance.now();
        this._loaded3dEnhancementIds.add(entry.dataset.id);
        this._startTiles3dFadeAnimation();
    }

    _startTiles3dFadeAnimation() {
        if (this._tiles3dFadeRaf) return;
        const durationMs = 240;
        const step = () => {
            this._tiles3dFadeRaf = null;
            const now = performance.now();
            let anyAnimating = false;
            let maxFade = 0;

            for (const entry of this._tiles3dEntries.values()) {
                if (!entry.ready) continue;
                if (entry.fadeProgress < 1) {
                    const t = Math.max(0, Math.min(1, (now - entry.fadeStartTime) / durationMs));
                    entry.fadeProgress = t * t * (3 - 2 * t);
                    if (entry.fadeProgress < 1) anyAnimating = true;
                }
                if (entry.fadeProgress > maxFade) maxFade = entry.fadeProgress;
            }

            this._pushTiles3dLayers();

            // Smoothly fade fallback buildings out during crossfade, then hide once complete
            const center = this.map?.getCenter?.();
            const centerCovered = center && this._active3dEnhancements.some(ds => {
                const entry = this._tiles3dEntries.get(ds.id);
                if (!entry || !entry.ready) return false;
                const sel = entry.tileset?.selectedTiles;
                if (!Array.isArray(sel) || !sel.some(t => !!(t.content?.gltf || t.content?.attributes))) return false;
                return this.mapEnhancements?.isInsideCoverage(ds, center.lng, center.lat);
            });
            if (centerCovered) {
                const pitchFade = MapRenderer._buildingPitchFade(this.map.getPitch());
                const fallbackFade = Math.max(0, 1 - maxFade);
                if (this.satelliteBuildingsLayer && this.map.getLayer(SatelliteBuildingsLayer.LAYER_ID)) {
                    if (fallbackFade <= 0.01) {
                        this._syncNativeBuildingLayerVisibility();
                    } else {
                        this.satelliteBuildingsLayer.setOpacity(Math.round(pitchFade * fallbackFade * 100) / 100);
                    }
                } else {
                    const buildingLayerIds = this._getStyleCapabilities().building3dLayerIds || [];
                    if (fallbackFade <= 0.01) {
                        this._syncNativeBuildingLayerVisibility();
                    } else {
                        buildingLayerIds.forEach(layerId => {
                            if (!this.map.getLayer(layerId)) return;
                            const baseOpacity = this._buildingBaseOpacities.get(layerId) ?? 1;
                            try {
                                this.map.setPaintProperty(layerId, 'fill-extrusion-opacity',
                                    Math.round(baseOpacity * pitchFade * fallbackFade * 100) / 100);
                            } catch (_) {}
                        });
                    }
                }
            }

            this.map?.triggerRepaint();
            if (anyAnimating) {
                this._tiles3dFadeRaf = requestAnimationFrame(step);
            }
        };
        this._tiles3dFadeRaf = requestAnimationFrame(step);
    }

    _pushTiles3dLayers() {
        if (!this._tiles3dDeckOverlay) return;
        const pitchFade = MapRenderer._buildingPitchFade(this.map?.getPitch?.() ?? 0);
        const satellite = this.viewState.renderSatelliteView === true;
        const satRoofs = satellite && this.viewState.renderSatelliteRoofs !== false;
        const grayRgb = this._getStyleBuildingColorRgb();
        const beforeId = this._tiles3dDeckInterleaved ? this._getTiles3dBeforeId() : undefined;
        const terrainKey = this.map?.getTerrain?.() ? 'terrain' : 'flat';
        const activeIds = new Set(this._active3dEnhancements.map(d => d.id));
        const layers = [];

        // Keep recently visited entries mounted (invisible when outside viewport) so panning or
        // zooming back to a visited city renders instantaneously from GPU memory.
        for (const [id, entry] of this._tiles3dEntries.entries()) {
            const ds = entry.dataset;
            const isActive = activeIds.has(id);
            // Match standard MapLibre translucent buildings (0.55) when satellite is on but satellite roofs are off
            const modeBaseOpacity = (satellite && !satRoofs) ? 0.55 : 1.0;
            const opacity = isActive ? Math.round(pitchFade * modeBaseOpacity * entry.fadeProgress * 100) / 100 : 0;
            // Keep visible whenever the dataset is active (even at low pitch or opacity 0) so
            // Tileset3D retains its viewport traversal and never requires panning to respawn tiles.
            const visible = isActive;
            const untexturedMap = !satRoofs;
            const tint = untexturedMap ? [...grayRgb, 255] : [255, 255, 255, 255];

            layers.push(new deck.Tile3DLayer({
                id: `reitti-tiles3d-${ds.id}`,
                data: ds.url,
                beforeId,
                visible,
                opacity,
                // Nudge a declared Tile3DLayer prop when aerial roof textures finish compositing
                // so deck.gl marks tile sublayers dirty and uploads the freshly painted roof canvas.
                pointSize: 1 + (this._tiles3dSkinVersion % 1000) * 0.0001,
                loadOptions: {
                    tileset: {
                        // Single-LoD leaf-only city tilesets (e.g. Hamburg LoD2, swisstopo) have empty
                        // parent nodes with geometricError ~10-24m. Keep SSE low (4px) and memory budget
                        // generous (512MB) so distant visible buildings render all the way to the horizon
                        // instead of cutting off halfway up the screen.
                        maximumScreenSpaceError: 4,
                        maxRequests: 64,
                        maximumMemoryUsage: 512,
                        cullWithChildrenBounds: false
                    }
                },
                onTilesetLoad: tileset => {
                    entry.tileset = tileset;
                    this._installTilesetSelectionWrapper(tileset);
                    this._kickTilesetWithMapViewport(ds.id, tileset);
                    this.map?.triggerRepaint();
                },
                onTileLoad: tileHeader => {
                    this._apply3dTileVerticalAlignment(tileHeader, ds);
                    this._apply3dTileMaterials(
                        tileHeader,
                        ds,
                        this.viewState.renderSatelliteView === true,
                        this._getStyleBuildingColorRgb()
                    );
                    const hasGeometry = !!(tileHeader?.content?.gltf || tileHeader?.content?.attributes);
                    if (hasGeometry) {
                        this._check3dEntryReady(entry);
                    }
                    this.map?.triggerRepaint();
                },
                onTileError: () => {},
                _getMeshColor: () => tint,
                _subLayerProps: {
                    scenegraph: {
                        _lighting: 'pbr',
                        opacity,
                        getColor: tint,
                        updateTriggers: {
                            getColor: [satellite, grayRgb.join(','), terrainKey, this._tiles3dSkinVersion]
                        }
                    }
                }
            }));
        }

        const props = { layers };
        if (this._tiles3dLightingMode !== satRoofs) {
            this._tiles3dLightingMode = satRoofs;
            props.effects = this._createTiles3dLightingEffects(satRoofs);
        }
        this._tiles3dLayers = layers;
        this._tiles3dDeckOverlay.setProps(props);
    }

    _estimateTilesetGroundElevation(tileset, lng, lat) {
        if (!tileset || !Number.isFinite(lng) || !Number.isFinite(lat)) return null;
        const lngRad = lng * (Math.PI / 180);
        const latRad = lat * (Math.PI / 180);
        let bestMinH = null;
        let bestDepth = -1;

        const visit = (node, depth) => {
            if (!node || depth > 32) return;
            const reg = node.header?.boundingVolume?.region;
            if (Array.isArray(reg) && reg.length >= 6) {
                if (lngRad < reg[0] || lngRad > reg[2] || latRad < reg[1] || latRad > reg[3]) {
                    return;
                }
                if (Number.isFinite(reg[4]) && depth >= bestDepth) {
                    bestDepth = depth;
                    bestMinH = reg[4];
                }
            }
            const children = node.children;
            if (Array.isArray(children) && children.length > 0) {
                for (let i = 0; i < children.length; i++) {
                    visit(children[i], depth + 1);
                }
            }
        };

        if (tileset.root) {
            visit(tileset.root, 0);
        }

        // Fallback for box-only bounding volumes or points between leaf tiles: use the nearest
        // loaded tile's ground elevation.
        if (bestMinH === null && Array.isArray(tileset.tiles) && tileset.tiles.length > 0) {
            let bestDistSq = Infinity;
            for (const tile of tileset.tiles) {
                const origin = tile?.content?.cartographicOrigin;
                if (!origin || !Number.isFinite(origin[0]) || !Number.isFinite(origin[1])) continue;
                const dLng = origin[0] - lng;
                const dLat = origin[1] - lat;
                const distSq = dLng * dLng + dLat * dLat;
                if (distSq < bestDistSq) {
                    const elev = this._getTileGroundElevation(tile) ?? this._orig3dOriginZ.get(tile);
                    if (Number.isFinite(elev)) {
                        bestDistSq = distSq;
                        bestMinH = elev;
                    }
                }
            }
        }

        if (Number.isFinite(bestMinH)) {
            tileset._reittiLastGroundElev = bestMinH;
            return bestMinH;
        }
        return Number.isFinite(tileset._reittiLastGroundElev) ? tileset._reittiLastGroundElev : null;
    }

    _create3dSelectionViewport(vp, tileset) {
        if (!vp || typeof deck === 'undefined' || !deck.WebMercatorViewport) return vp;
        if (!Number.isFinite(vp.longitude) || !Number.isFinite(vp.latitude) || !Number.isFinite(vp.zoom)) {
            return vp;
        }
        const hasTerrain = !!this.map?.getTerrain?.();
        const vpElev = vp.position?.[2];
        let targetElev = Number.isFinite(vpElev) ? vpElev : 0;
        if (!hasTerrain || targetElev === 0) {
            const estElev = this._estimateTilesetGroundElevation(tileset, vp.longitude, vp.latitude);
            if (Number.isFinite(estElev)) {
                targetElev = estElev;
            }
        }
        try {
            return new deck.WebMercatorViewport({
                id: vp.id,
                width: vp.width,
                height: vp.height,
                longitude: vp.longitude,
                latitude: vp.latitude,
                zoom: vp.zoom,
                pitch: vp.pitch,
                bearing: vp.bearing,
                position: [0, 0, targetElev],
                nearZMultiplier: 0.01,
                farZMultiplier: 10,
                fovy: vp.fovy
            });
        } catch (_) {
            return vp;
        }
    }

    _installTilesetSelectionWrapper(tileset) {
        if (!tileset || tileset._reittiSelectionWrapped || typeof tileset.selectTiles !== 'function') return;
        tileset._reittiSelectionWrapped = true;
        const origSelectTiles = tileset.selectTiles.bind(tileset);
        tileset.selectTiles = (viewports = null) => {
            if (!viewports) {
                return origSelectTiles(viewports);
            }
            const list = Array.isArray(viewports) ? viewports : [viewports];
            const adjusted = list.map(vp => this._create3dSelectionViewport(vp, tileset));
            return origSelectTiles(adjusted);
        };
    }

    _flushTiles3dViewport() {
        if (!this.map || !this._tiles3dDeckOverlay || this._active3dEnhancements.length === 0) return;
        if (this._tiles3dFlushRaf) {
            cancelAnimationFrame(this._tiles3dFlushRaf);
            this._tiles3dFlushRaf = null;
        }
        // In interleaved MapLibreOverlay mode, Tile3DLayer.activateViewport() flags viewportChanged
        // for the next render pass. Trigger two RAF frames after zoom/move/pitch ends and kick
        // any active tileset whose viewport still lags the settled camera.
        this._tiles3dFlushRaf = requestAnimationFrame(() => {
            this._tiles3dFlushRaf = null;
            this.map?.triggerRepaint();
            this._tiles3dFlushRaf = requestAnimationFrame(() => {
                this._tiles3dFlushRaf = null;
                const mapZoom = this.map?.getZoom?.();
                const mapPitch = this.map?.getPitch?.();
                const center = this.map?.getCenter?.();
                const canvas = this.map?.getCanvas?.();
                const elev = this.map?.getCenterElevation?.() ?? 0;
                const deckInst = this._tiles3dDeckOverlay?._deck;
                for (const ds of this._active3dEnhancements) {
                    const entry = this._tiles3dEntries.get(ds.id);
                    const ts = entry?.tileset;
                    if (!ts || typeof ts.selectTiles !== 'function') continue;
                    const layer = deckInst?.layerManager?.getLayers?.()
                        ?.find(l => l.id === `reitti-tiles3d-${ds.id}`);
                    const lvp = layer?.state?.lastUpdatedViewports
                        ? Object.values(layer.state.lastUpdatedViewports)[0]
                        : null;
                    if (lvp && Number.isFinite(mapZoom)
                        && (Math.abs(lvp.zoom - mapZoom) > 0.02 || Math.abs(lvp.pitch - mapPitch) > 0.2)
                        && center && canvas && typeof deck !== 'undefined' && deck.WebMercatorViewport) {
                        const freshVp = new deck.WebMercatorViewport({
                            id: lvp.id || 'maplibre',
                            width: canvas.clientWidth || lvp.width,
                            height: canvas.clientHeight || lvp.height,
                            longitude: center.lng,
                            latitude: center.lat,
                            zoom: mapZoom,
                            pitch: mapPitch,
                            bearing: this.map.getBearing(),
                            position: [0, 0, Number.isFinite(elev) ? elev : 0],
                            nearZMultiplier: 0.01,
                            farZMultiplier: 10
                        });
                        ts.selectTiles([freshVp])
                            .then(() => {
                                this._syncNativeBuildingLayerVisibility();
                                this.map?.triggerRepaint();
                            })
                            .catch(() => {});
                    }
                }
                this.map?.triggerRepaint();
                this._syncNativeBuildingLayerVisibility();
            });
        });
    }

    _kickTilesetWithMapViewport(datasetId, tileset) {
        if (!tileset || typeof tileset.selectTiles !== 'function') return;
        const deckInst = this._tiles3dDeckOverlay?._deck;
        const layer = deckInst?.layerManager?.getLayers?.()
            ?.find(l => l.id === `reitti-tiles3d-${datasetId}`);
        const lastVps = layer?.state?.lastUpdatedViewports
            ? Object.values(layer.state.lastUpdatedViewports)
            : [];
        const viewports = lastVps.length > 0 ? lastVps : (deckInst?.getViewports?.() || []);
        if (viewports.length > 0) {
            tileset.selectTiles(viewports)
                .then(() => {
                    this._syncNativeBuildingLayerVisibility();
                    this.map?.triggerRepaint();
                })
                .catch(() => {});
        }
    }

    _ensureTiles3dDeckOverlay() {
        if (this._tiles3dDeckOverlay) return this._tiles3dDeckOverlay;
        if (typeof deck === 'undefined' || !deck.MapLibreOverlay) return null;
        const satellite = this.viewState.renderSatelliteView === true;
        this._tiles3dLightingMode = satellite;
        const effects = this._createTiles3dLightingEffects(satellite);
        const views = deck.MapView
            ? [new deck.MapView({ id: 'maplibre', farZMultiplier: 10, nearZMultiplier: 0.1 })]
            : undefined;
        for (const interleaved of [true, false]) {
            try {
                const overlay = new deck.MapLibreOverlay({
                    interleaved,
                    views,
                    layers: [],
                    effects
                });
                this.map.addControl(overlay);
                this._tiles3dDeckOverlay = overlay;
                this._tiles3dDeckInterleaved = interleaved;
                return overlay;
            } catch (err) {
                console.warn(`Unable to create 3D Tiles overlay (interleaved=${interleaved}):`, err);
            }
        }
        return null;
    }

    _clearEnhancementBuildings3d() {
        if (this._tiles3dFadeRaf) {
            cancelAnimationFrame(this._tiles3dFadeRaf);
            this._tiles3dFadeRaf = null;
        }
        if (this._tiles3dFlushRaf) {
            cancelAnimationFrame(this._tiles3dFlushRaf);
            this._tiles3dFlushRaf = null;
        }
        if (this._tiles3dSkinRefreshTimer) {
            clearTimeout(this._tiles3dSkinRefreshTimer);
            this._tiles3dSkinRefreshTimer = null;
        }
        for (const entry of this._tiles3dEntries.values()) {
            if (entry.graceTimer) clearTimeout(entry.graceTimer);
        }
        this._tiles3dEntries.clear();
        this._active3dEnhancements = [];
        this._loaded3dEnhancementIds.clear();
        this._lastTiles3dSignature = '';
        this._lastTiles3dMaterialKey = '';
        this._tiles3dLayers = [];
        if (this._tiles3dDeckOverlay) {
            try {
                this._tiles3dDeckOverlay.setProps({ layers: [] });
            } catch (_) {}
        }
    }

    _syncEnhancementBuildings3d() {
        if (!this.map || !this.mapEnhancements) return;
        const is3d = this.viewState.is3d === true && this.viewState.renderBuildings === true;
        if (!is3d || typeof deck === 'undefined' || !deck.Tile3DLayer) {
            const hadActive = this._active3dEnhancements.length > 0;
            this._clearEnhancementBuildings3d();
            if (hadActive) {
                this._syncNativeBuildingLayerVisibility();
            }
            return;
        }
        this.mapEnhancements.ensureLoaded().then(loaded => {
            if (!loaded || !this.map) return;
            if (!(this.viewState.is3d === true && this.viewState.renderBuildings === true)) return;

            const bounds = this.map.getBounds();
            const zoom = this.map.getZoom();
            const satellite = this.viewState.renderSatelliteView === true;
            const mode = satellite ? 'satellite' : 'map';
            const terrainKey = this.map.getTerrain() ? 'terrain' : 'flat';
            const active = this.mapEnhancements.getBuildings3dForBounds(
                [bounds.getWest(), bounds.getSouth(), bounds.getEast(), bounds.getNorth()], zoom, mode);

            const grayRgb = this._getStyleBuildingColorRgb();
            const satRoofsKey = (satellite && this.viewState.renderSatelliteRoofs !== false) ? 'roofs' : 'plain';
            const materialKey = `${mode}:${satRoofsKey}:${terrainKey}:${grayRgb.join(',')}`;
            const activeIdsKey = active.map(d => d.id).sort().join(',');
            const signature = `${materialKey}:${activeIdsKey}`;
            if (signature === this._lastTiles3dSignature) {
                this._syncNativeBuildingLayerVisibility();
                return;
            }
            const materialChanged = materialKey !== this._lastTiles3dMaterialKey;
            this._lastTiles3dSignature = signature;
            this._lastTiles3dMaterialKey = materialKey;

            const hadActive = this._active3dEnhancements.length > 0;
            this._active3dEnhancements = active;

            // Retain up to 2 recently visited datasets in memory (hidden when inactive) so zooming
            // out and back in or panning back renders instantaneously.
            const activeIds = new Set(active.map(d => d.id));
            const nowMs = Date.now();
            for (const ds of active) {
                const existing = this._tiles3dEntries.get(ds.id);
                if (existing) {
                    existing.lastUsedAt = nowMs;
                }
            }
            const inactiveEntries = [...this._tiles3dEntries.entries()]
                .filter(([id]) => !activeIds.has(id))
                .sort((a, b) => (a[1].lastUsedAt || 0) - (b[1].lastUsedAt || 0));
            const maxRetainedInactive = 2;
            for (let i = 0; i < inactiveEntries.length - maxRetainedInactive; i++) {
                const [id, entry] = inactiveEntries[i];
                if (entry.graceTimer) clearTimeout(entry.graceTimer);
                this._tiles3dEntries.delete(id);
                this._loaded3dEnhancementIds.delete(id);
            }

            if (active.length === 0) {
                if (this._tiles3dDeckOverlay && this._tiles3dEntries.size > 0) {
                    this._pushTiles3dLayers();
                }
                if (hadActive) {
                    this._syncNativeBuildingLayerVisibility();
                }
                return;
            }

            const overlay = this._ensureTiles3dDeckOverlay();
            if (!overlay) {
                this._active3dEnhancements = [];
                return;
            }

            for (const ds of active) {
                if (!this._tiles3dEntries.has(ds.id)) {
                    this._tiles3dEntries.set(ds.id, {
                        dataset: ds,
                        tileset: null,
                        ready: false,
                        fadeProgress: 0,
                        fadeStartTime: 0,
                        graceTimer: null,
                        lastUsedAt: nowMs
                    });
                }
            }

            // Only rebuild/re-upload glTF materials & alignment when mode/terrain/style actually changed;
            // zooming out and back in simply toggles visibility on already-uploaded GPU geometry.
            if (materialChanged) {
                this._reapplyAllLoaded3dTiles();
            } else {
                this._pushTiles3dLayers();
            }
            // Kick tileset selection for retained entries that just became active again using MapLibre's viewport
            for (const ds of active) {
                const entry = this._tiles3dEntries.get(ds.id);
                if (entry?.tileset) {
                    this._kickTilesetWithMapViewport(ds.id, entry.tileset);
                }
            }
            this._syncNativeBuildingLayerVisibility();
        }).catch(err => {
            console.warn('Enhancement 3D sync failed', err);
        });
    }

    async _switchSatelliteLayer(enable) {
        this._ensureStyleCompatibilityLayers();
        this._applySatellitePaintProperties(enable);
        if (this.mapEnhancements) {
            if (enable) {
                this._scheduleEnhancementSync(50);
            } else {
                this._removeEnhancementImagery();
                this._scheduleEnhancementSync(50);
            }
        }
        await this._waitForIdle();
    }

    _applySatellitePaintProperties(enable) {
        if (!this.map || !this.map.getStyle) return;

        const satelliteLayerId = this._getStyleCapabilities().satelliteLayerId;
        if (!satelliteLayerId || !this.map.getLayer || !this.map.getLayer(satelliteLayerId)) return;

        this.map.setLayoutProperty(satelliteLayerId, 'visibility', enable ? 'visible' : 'none');
        this.map.setPaintProperty(satelliteLayerId, 'raster-opacity', enable ? 1 : 0);

        const style = this.map.getStyle();
        if (!style || !Array.isArray(style.layers)) return;

        const targetTypes = ['fill', 'background', 'fill-extrusion', 'line'];
        const protectedLayers = new Set([
            satelliteLayerId,
            'sky',
            MapRenderer.PANORAMAX_SEQUENCES_LAYER_ID,
            MapRenderer.PANORAMAX_PICTURES_LAYER_ID,
            MapRenderer.PANORAMAX_GRID_LAYER_ID,
            MapRenderer.PANORAMAX_HIGHLIGHT_LINE_LAYER_ID,
            MapRenderer.PANORAMAX_HIGHLIGHT_DOT_LAYER_ID,
            ...Array.from(this._enhancementImageryLayers.values()).map(entry => entry.layerId),
            ...(typeof SatelliteBuildingsLayer === 'function' ? [SatelliteBuildingsLayer.LAYER_ID] : []),
            ...(this._getStyleCapabilities().building3dLayerIds || [])
        ]);

        if (enable) {
            style.layers.forEach(layer => {
                if (protectedLayers.has(layer.id)) return;

                if (targetTypes.includes(layer.type)) {
                    try {
                        if (MapRenderer._isSatelliteRoadOverlayLayer(layer)) {
                            const idLower = String(layer.id || '').toLowerCase();
                            const isMajorArtery = idLower.includes('motorway') || idLower.includes('trunk');
                            const isMinor = idLower.includes('minor');
                            const roadColor = isMajorArtery ? 'rgba(253, 230, 170, 0.9)' : 'rgba(255, 255, 255, 0.85)';
                            const roadOpacity = isMajorArtery ? 0.48 : (isMinor ? 0.25 : 0.36);

                            this._cacheAndSetPaintProperty(layer.id, 'line-color', roadColor);
                            this._cacheAndSetPaintProperty(layer.id, 'line-opacity', roadOpacity);

                            const origWidth = this.map.getPaintProperty(layer.id, 'line-width');
                            if (origWidth !== undefined) {
                                this._cacheAndSetPaintProperty(
                                    layer.id,
                                    'line-width',
                                    MapRenderer._scaleWidthExpression(origWidth, 0.45)
                                );
                            }
                        } else {
                            let opacityProp = '';
                            if (layer.type === 'line') opacityProp = 'line-opacity';
                            if (layer.type === 'fill') opacityProp = 'fill-opacity';
                            if (layer.type === 'fill-extrusion') opacityProp = 'fill-extrusion-opacity';
                            if (layer.type === 'background') opacityProp = 'background-opacity';
                            if (opacityProp) {
                                this._cacheAndSetPaintProperty(layer.id, opacityProp, 0);
                            }
                        }
                    } catch (_) {
                        // Layer might not be present yet; ignore
                    }
                    return;
                }

                // Restyle map text labels for crisp legibility over satellite imagery
                if (layer.type === 'symbol') {
                    const idLower = String(layer.id || '').toLowerCase();
                    const sourceLayerLower = String(layer['source-layer'] || '').toLowerCase();
                    const hasTextField = layer.layout && layer.layout['text-field'] !== undefined;
                    if (!hasTextField || idLower.includes('shield')) return;

                    let textColor = '#ffffff';
                    let haloColor = 'rgba(15, 23, 42, 0.88)';
                    let haloWidth = 1.1;
                    let haloBlur = 0.5;

                    if (sourceLayerLower.includes('water') || idLower.includes('water')) {
                        textColor = '#bae6fd';
                        haloColor = 'rgba(12, 26, 46, 0.85)';
                        haloWidth = 1.0;
                        haloBlur = 0.4;
                    } else if (sourceLayerLower.includes('transportation') || idLower.includes('highway')
                        || idLower.includes('road') || idLower.includes('street')) {
                        textColor = '#f1f5f9';
                        haloColor = 'rgba(15, 23, 42, 0.88)';
                        haloWidth = 1.0;
                        haloBlur = 0.4;
                    } else if (sourceLayerLower.includes('poi') || idLower.includes('poi')) {
                        textColor = '#e2e8f0';
                        haloColor = 'rgba(15, 23, 42, 0.85)';
                        haloWidth = 1.0;
                        haloBlur = 0.4;
                    }

                    try {
                        this._cacheAndSetPaintProperty(layer.id, 'text-color', textColor);
                        this._cacheAndSetPaintProperty(layer.id, 'text-halo-color', haloColor);
                        this._cacheAndSetPaintProperty(layer.id, 'text-halo-width', haloWidth);
                        this._cacheAndSetPaintProperty(layer.id, 'text-halo-blur', haloBlur);
                    } catch (_) {}
                }
            });
        } else {
            this._restoreSatellitePaintProperties();
        }

        if (enable) {
            this._resolveActiveSatelliteTemplate();
            const hillshadeLayerId = this._getStyleCapabilities().hillshadeLayerId;
            if (hillshadeLayerId && this.map.getLayer(hillshadeLayerId)) {
                try {
                    this._cacheAndSetPaintProperty(hillshadeLayerId, 'hillshade-exaggeration', 0.25);
                    this._cacheAndSetPaintProperty(hillshadeLayerId, 'hillshade-highlight-color', 'rgba(255, 255, 255, 0)');
                    this._cacheAndSetPaintProperty(hillshadeLayerId, 'hillshade-shadow-color', 'rgba(0, 0, 0, 0.35)');
                } catch (_) {}
            }
        }

        this._enhanceBuilding3dLayers();
        this._syncSatelliteBuildingsLayer();
        this._updateBuildingOpacityForPitch(true);
    }

    _extractTerrainUrl() {
        const terrainSourceId = this._getStyleCapabilities().terrainSourceId;
        if (!terrainSourceId) return null;

        const style = this.map.getStyle();
        if (style?.sources?.[terrainSourceId]) {
            const sourceDef = style.sources[terrainSourceId];
            const profile = this._detectProfile(sourceDef);
            const tileSize = sourceDef.tileSize;
            const maxzoom = sourceDef.maxzoom;

            if (sourceDef.tiles && sourceDef.tiles.length > 0) {
                return { type: 'template', value: sourceDef.tiles[0], profile: profile, tileSize: tileSize, maxzoom: maxzoom };
            }

            if (sourceDef.url) {
                return { type: 'manifest', value: sourceDef.url, profile: profile, tileSize: tileSize, maxzoom: maxzoom };
            }
        }
        return null;
    }

    _detectProfile(sourceDef) {
        if (sourceDef.encoding === 'terrarium') return this.TERRAIN_PROFILES.TERRARIUM;

        // Fallback based on attribution/name
        const attr = (sourceDef.attribution || "").toLowerCase();
        if (attr.includes("maptiler")) return this.TERRAIN_PROFILES.MAPTILER;

        return this.TERRAIN_PROFILES.TERRARIUM;
    }


    async _switchTerrainLayer(enable) {
        this._ensureStyleCompatibilityLayers();
        const capabilities = this._getStyleCapabilities();
        const terrainSourceId = capabilities.terrainSourceId;
        const hillshadeLayerId = capabilities.hillshadeLayerId;
        const hasHillshading = !!hillshadeLayerId && !!this.map.getLayer && this.map.getLayer(hillshadeLayerId);

        if (!terrainSourceId || !this.map.getSource(terrainSourceId)) {
            this.terrainLayer = null;
            this.map.setTerrain(null);
            return;
        }

        if (enable) {
            // Get URL safely
            let terrainData = this._extractTerrainUrl();

            if (!terrainData) {
                console.warn("Terrain source definition not found in style.");
                return;
            }

            let finalTileUrl;

            // Handle the two types detected
            if (terrainData.type === 'manifest') {
                const response = await fetch(terrainData.value);
                const tileJson = await response.json();
                terrainData.profile = this._detectProfile(tileJson);
                finalTileUrl = tileJson.tiles[0];
                terrainData.tileSize = tileJson.tileSize || terrainData.tileSize;
                terrainData.maxzoom = tileJson.maxzoom || terrainData.maxzoom;
            } else {
                finalTileUrl = terrainData.value;
            }

            if (hasHillshading) {
                this.map.setLayoutProperty(hillshadeLayerId, 'visibility', 'visible');
            }

            this.terrainLayer = new deck.TerrainLayer({
                id: 'terrain-loader',
                elevationData: finalTileUrl,
                elevationDecoder: terrainData.profile.decoder,
                // Use the same DEM tile size as the MapLibre source so both
                // terrain systems drape data onto the same elevation mesh.
                tileSize: terrainData.tileSize || 512,
                minZoom: 0,
                maxZoom: terrainData.maxzoom || 14,
                operation: 'terrain',
                // deck.gl only rebuilds the TerrainExtension height map when the
                // viewport or the terrain layer identity changes, never when DEM
                // tiles finish loading. A truthy transitions prop makes the height
                // map refresh on every render, so paths re-drape as soon as tiles
                // arrive. Workaround for https://github.com/visgl/deck.gl/issues/10335
                transitions: {},
                loadOptions: {
                    terrain: {
                        maxRequests: 6
                    },
                    fetch: { priority: 'high' } }
            });

            // Set MapLibre terrain
            this.map.setTerrain({
                source: terrainSourceId,
                exaggeration: 1
            });

        } else {
            this.terrainLayer = null;
            if (hasHillshading) {
                this.map.setLayoutProperty(hillshadeLayerId, 'visibility', 'none');
            }

            this.map.setTerrain(null);
        }
        this._terrainExtension = null;
        this._layerContextKey = null; // Force rebuild
        this._refreshExtensionLayers();
        this._notifyTerrainChange();
        if (this.mapEnhancements) {
            this._syncEnhancementBuildings3d();
        }
    }

    _switchMapBuildingLayer() {
        this._ensureStyleCompatibilityLayers();
        this._enhanceBuilding3dLayers();
        this._syncSatelliteBuildingsLayer();
        this._updateBuildingOpacityForPitch(true);
        if (this.mapEnhancements) this._syncEnhancementBuildings3d();
    }

    setHighlight({ managerId, startTime, endTime }) {
        const manager = this.gpsDataManagers.find(m => m.id === managerId);
        if (!manager) {
            console.warn(`Manager with id ${managerId} not found.`);
            return null;
        }

        // Determine which data buffer to use. 'cleaned' is usually best for trips.
        const tripData = manager.getLayerData('cleaned', this.viewState.aggregated);
        if (!tripData || !tripData.attributes || !tripData.attributes.getPath || !tripData.attributes.getTimestamps) {
            console.warn("Trip data is missing the required binary attributes for highlighting.");
            this.clearHighlight();
            return null;
        }

        const pathAttribute = tripData.attributes.getPath;
        const timeAttribute = tripData.attributes.getTimestamps;
        const bufferValue = pathAttribute.value; // The giant Float32Array

        // Convert byte-based stride and offsets to float-based indices
        const strideInFloats = pathAttribute.stride / 4; // e.g., 24 bytes / 4 = 6 floats
        const pathOffsetInFloats = pathAttribute.offset / 4; // e.g., 0 bytes / 4 = 0
        const timeOffsetInFloats = timeAttribute.offset / 4; // e.g., 12 bytes / 4 = 3

        const segmentPath = [];
        const numVertices = bufferValue.length / strideInFloats;

        for (let i = 0; i < numVertices; i++) {
            // Calculate the starting index for this vertex in the flat buffer
            const baseIndex = i * strideInFloats;

            // Extract the timestamp
            const timestamp = bufferValue[baseIndex + timeOffsetInFloats];

            // Check if the point is within the desired time range
            if (timestamp >= startTime && timestamp <= endTime) {
                // If it is, extract the position [lng, lat, alt]
                const point = [
                    bufferValue[baseIndex + pathOffsetInFloats + 0], // Lng
                    bufferValue[baseIndex + pathOffsetInFloats + 1], // Lat
                    bufferValue[baseIndex + pathOffsetInFloats + 2]  // Alt (or Z)
                ];
                segmentPath.push(point);
            }
        }

        if (segmentPath.length === 0) {
            console.warn("No data points found for the given time range.");
            this.clearHighlight(); // Clear any existing highlight
            return null;
        }

        // Create the new highlight layer
        this.highlightLayer = new deck.PathLayer({
            id: 'highlight-segment',
            data: [{ path: segmentPath }], // Data is an array with one object that has a 'path' property
            widthMinPixels: 6, // Make it thick and obvious
            getColor: [255, 255, 0, 255], // Bright yellow for high visibility
            capRounded: true,
            jointRounded: true,
            // Add terrain extension if needed
            extensions: this.viewState.renderTerrain ? [new deck._TerrainExtension()] : [],
            terrainDrawMode: this.viewState.renderTerrain ? 'offset' : undefined,
        });

        this._rerenderOverlays();

        // Calculate and return the bounds
        const bounds = new maplibregl.LngLatBounds();
        segmentPath.forEach(point => {
            bounds.extend([point[0], point[1]]); // Extend bounds for each point in the segment
        });
        return bounds;
    }

    /**
     * Removes the highlight layer from the map.
     */
    clearHighlight() {
        if (this.highlightLayer) {
            this.highlightLayer = null;
            this._rerenderOverlays(); // Trigger a re-render to remove the layer
        }
    }

    /**
     * Add an avatar marker at the specified coordinates
     */
    addAvatarMarker(userId, lat, lng, userData) {
        const SIZE = 40;

        // Calculate initial opacity
        const opacity = this._calculateAvatarOpacity(userData.timestamp);

        // Outer container - NO position:relative, MapLibre controls this
        const container = document.createElement('div');
        container.style.cssText =
            'width:' + SIZE + 'px;height:' + SIZE + 'px;cursor:pointer;z-index:1000;';

        // Inner wrapper for proper positioning
        const inner = document.createElement('div');
        inner.style.cssText =
            'width:' + SIZE + 'px;height:' + SIZE + 'px;position:relative;';

        const circle = document.createElement('div');
        circle.className = 'avatar-marker';
        circle.style.opacity = opacity;
        circle.style.transition = 'opacity 0.5s ease-in-out';

        const fallback = document.createElement('span');
        fallback.className = 'avatar-marker-initials';
        fallback.textContent = userData.avatarFallback || '';
        circle.appendChild(fallback);

        let img = null;
        if (userData.avatarUrl) {
            img = document.createElement('img');
            img.src = userData.avatarUrl;
            img.alt = '';
            img.className = 'avatar-marker-img';
            img.addEventListener('error', () => img.remove(), { once: true });
            circle.appendChild(img);
        }

        inner.appendChild(circle);
        container.appendChild(inner);

        // Create MapLibre GL marker
        const marker = new maplibregl.Marker({
            element: container,
            anchor: 'center',
            offset: [-5, 0]
        }).setLngLat([lng, lat]).addTo(this.map);

        // Store additional data with the marker for updates
        marker._avatarData = {
            userId: userId,
            userData: userData,
            color: userData.color,
            imgElement: img,
            element: circle
        };

        // Add popup with detailed user info
        const popup = new maplibregl.Popup({
            offset: 25,
            maxWidth: '500px',
            closeButton: false
        });

        container.addEventListener('pointerenter', (e) => {
            e.stopPropagation();
            e.stopImmediatePropagation();
            popup.setLngLat([lng, lat]).addTo(this.map);
        }, { capture: true });

        container.addEventListener('pointerleave', (e) => {
            e.stopPropagation();
            e.stopImmediatePropagation();
            popup.remove();
        }, { capture: true });

        marker.setPopup(popup);
        this.updateMarkerPopup(marker, lat, lng, userData);
        this.avatarMarkers.set(userId, marker);
    }

    /**
     * Update avatar positions to latest known locations
     */
    updateAvatarPositions() {
        const activeUserIds = new Set();
        // Update existing markers or create new ones
        this._getVisibleManagers().forEach(manager => {
            const userConfig = manager.config;
            const latestLocation = manager.lastLocation;

            if (latestLocation && userConfig) {
                activeUserIds.add(manager.id);

                const existingMarker = this.avatarMarkers.get(manager.id);
                if (existingMarker) {
                    // Move existing marker to new position
                    existingMarker.setLngLat([latestLocation.longitude, latestLocation.latitude]);

                    // Update user data with new timestamp
                    existingMarker._avatarData.userData = {
                        avatarUrl: userConfig.avatarUrl ? window.contextPath + userConfig.avatarUrl : null,
                        avatarFallback: userConfig.avatarFallback,
                        displayName: userConfig.displayName,
                        timestamp: latestLocation.timestamp,
                        color: userConfig.color
                    };

                    // Update opacity based on new timestamp
                    const opacity = this._calculateAvatarOpacity(latestLocation.timestamp);
                    const markerElement = existingMarker._avatarData.element || existingMarker._avatarData.imgElement;
                    if (markerElement) {
                        markerElement.style.opacity = opacity;
                    }

                    // Update popup content with new timestamp
                    this.updateMarkerPopup(existingMarker, latestLocation.latitude, latestLocation.longitude, {
                        avatarUrl: userConfig.avatarUrl ? window.contextPath + userConfig.avatarUrl : null,
                        avatarFallback: userConfig.avatarFallback,
                        displayName: userConfig.displayName,
                        timestamp: latestLocation.timestamp,
                        color: userConfig.color
                    });
                } else {
                    this.addAvatarMarker(
                        manager.id,
                        latestLocation.latitude,
                        latestLocation.longitude,
                        {
                            avatarUrl: userConfig.avatarUrl ? window.contextPath + userConfig.avatarUrl : null,
                            avatarFallback: userConfig.avatarFallback,
                            displayName: userConfig.displayName,
                            timestamp: latestLocation.timestamp,
                            color: userConfig.color
                        }
                    );
                }
            }
        });

        // Remove markers for users that no longer have location data
        for (const [userId, marker] of this.avatarMarkers) {
            if (!activeUserIds.has(userId)) {
                marker.remove();
                this.avatarMarkers.delete(userId);
            }
        }
    }
    /**
     * Update marker popup content
     */
    updateMarkerPopup(marker, lat, lng, userData) {
        const formatTimestamp = (timestamp) => {
            if (!timestamp) return t('common.unknown') || 'Unknown';
            const date = new Date(timestamp);
            return date.toLocaleString();
        };

        const formatCoordinates = (lat, lng) => {
            return `${lat.toFixed(6)}, ${lng.toFixed(6)}`;
        };

        const popupContent = `
        <div class="map-popup">
            <div class="sel-info-head">
                <div class="sel-info-title">
                    ${t('map.auto-update.latest-location')}
                </div>
            </div>
            <div class="sel-info-row">
                <span class="k">${t('common.user')}:</span>
                <span class="v sel-info-tag">
                    <span class="swatch" style="background:${userData.color}"></span>${userData.displayName}
                </span>
            </div>
            <div class="sel-info-row">
                <span class="k">${t('common.time')}:</span>
                <span class="v mono">${formatTimestamp(userData.timestamp)}</span>
            </div>
           <div class="sel-info-row">
                <span class="k">${t('common.position')}:</span>
                <span class="v mono">${formatCoordinates(lat, lng)}</span>
            </div>
            <div class="sel-info-row">
                <span class="k">${t('common.last-updated')}:</span>
                <span class="v mono">${this._formatTimeAgo(userData.timestamp)}</span>
            </div>
        </div>
    `;

        marker.getPopup().setHTML(popupContent);
    }
    /**
     * Remove all avatar markers from the map
     */
    removeAvatarMarkers() {
        this.avatarMarkers.forEach(marker => {
            marker.remove();
        });
        this.avatarMarkers.clear();
    }

    _calculateAvatarOpacity(timestamp) {
        if (!timestamp) return 1.0;

        const now = Date.now();
        const ageMs = now - new Date(timestamp);
        const ageMinutes = ageMs / (1000 * 60);

        if (ageMinutes <= 10) {
            return 1.0;
        }

        if (ageMinutes <= 180) {
            const progress = (ageMinutes - 10) / (180 - 10);
            return 1.0 - (0.9 * progress);
        }
        return 0.1;
    }

    _formatTimeAgo(timestamp) {
        if (!timestamp) return t('common.unknown') || 'Unknown';

        const now = Date.now();
        const diffMs = now - new Date(timestamp);
        const diffMinutes = Math.floor(diffMs / (1000 * 60));
        const diffHours = Math.floor(diffMs / (1000 * 60 * 60));

        if (diffMinutes < 1) {
            return t('common.just-now') || 'Just now';
        } else if (diffMinutes < 60) {
            return `${t('common.minutes-ago', [diffMinutes]) || 'minutes ago'}`;
        } else if (diffHours < 24) {
            return `${t('common.hours-ago', [diffHours]) || 'hours ago'}`;
        } else {
            const diffDays = Math.floor(diffHours / 24);
            return `${t('common.days-ago', [diffDays]) || 'days ago'}`;
        }
    }

    setSelectedManager(managerId) {
        console.log("setting selected manager to", managerId);
        this.selectedManager = managerId;
        // Invalidate context so next _buildLayers does a full rebuild
        this._layerContextKey = null;
        if (this.element.classList.contains('is-loaded') && this.gpsDataManagers.length > 0) {
            this._doRefitBounds({ forceLatestFit: true });
        }
        if (this.showAvatars) {
            this.updateAvatarPositions();
        }
    }
}

MapRenderer.rtlTextPluginConfigured = false;
MapRenderer.EXTENSION_PLACEMENT_RANKS = Object.freeze({
    'behind-buildings': 0,
    'above-buildings': 1,
    'below-paths': 2,
    'top': 3
});
MapRenderer.ensureWorkerUrl();
