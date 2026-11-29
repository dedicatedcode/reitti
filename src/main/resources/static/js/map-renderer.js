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
        this._pitchBearingAllowed = true;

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
        await this._switchMapBuildingLayer(this.viewState.renderBuildings && this.viewState.is3d);
        await this._switchTerrainLayer(this.viewState.renderTerrain);
        await this._switchSatelliteLayer(this.viewState.renderSatelliteView);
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
            await this._switchMapBuildingLayer(this.viewState.renderBuildings && this.viewState.is3d);
            await this._switchTerrainLayer(this.viewState.renderTerrain);
            await this._switchSatelliteLayer(this.viewState.renderSatelliteView);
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
            if (buildingsChanged) {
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

        // 3) Buildings if changed
        if (buildingsChanged) {
            this._switchMapBuildingLayer(next.renderBuildings && next.is3d);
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
        this.satelliteHiddenPaintProperties.clear();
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

    async _switchSatelliteLayer(enable) {
        this._ensureStyleCompatibilityLayers();
        this._applySatellitePaintProperties(enable);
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
            ...(this._getStyleCapabilities().building3dLayerIds || [])
        ]);

        style.layers.forEach(layer => {
            if (targetTypes.includes(layer.type) && !protectedLayers.has(layer.id)) {
                let opacityProp = '';
                if (layer.type === 'line') opacityProp = 'line-opacity';
                if (layer.type === 'fill') opacityProp = 'fill-opacity';
                if (layer.type === 'fill-extrusion') opacityProp = 'fill-extrusion-opacity';
                if (layer.type === 'background') opacityProp = 'background-opacity';

                try {
                    const cacheKey = `${layer.id}:${opacityProp}`;
                    if (enable) {
                        if (!this.satelliteHiddenPaintProperties.has(cacheKey)) {
                            this.satelliteHiddenPaintProperties.set(cacheKey, this.map.getPaintProperty(layer.id, opacityProp));
                        }
                        this.map.setPaintProperty(layer.id, opacityProp, 0);
                    } else if (this.satelliteHiddenPaintProperties.has(cacheKey)) {
                        this.map.setPaintProperty(layer.id, opacityProp, this.satelliteHiddenPaintProperties.get(cacheKey));
                        this.satelliteHiddenPaintProperties.delete(cacheKey);
                    }
                } catch (_) {
                    // Layer might not be present yet; ignore
                }
            }
        });

        // Buildings: keep a faint extrusion over satellite if desired
        (this._getStyleCapabilities().building3dLayerIds || []).forEach(layerId => {
            if (!this.map.getLayer || !this.map.getLayer(layerId)) return;
            try {
                const opacityProp = 'fill-extrusion-opacity';
                const cacheKey = `${layerId}:${opacityProp}`;
                if (enable) {
                    if (!this.satelliteHiddenPaintProperties.has(cacheKey)) {
                        this.satelliteHiddenPaintProperties.set(cacheKey, this.map.getPaintProperty(layerId, opacityProp));
                    }
                    this.map.setPaintProperty(layerId, opacityProp, 0.6);
                } else if (this.satelliteHiddenPaintProperties.has(cacheKey)) {
                    this.map.setPaintProperty(layerId, opacityProp, this.satelliteHiddenPaintProperties.get(cacheKey));
                    this.satelliteHiddenPaintProperties.delete(cacheKey);
                }
            } catch (_) {}
        });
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

    }

    _switchMapBuildingLayer(is3d) {
        this._ensureStyleCompatibilityLayers();
        (this._getStyleCapabilities().building3dLayerIds || []).forEach(layerId => {
            if (!this.map.getLayer || !this.map.getLayer(layerId)) return;
            this.map.setLayoutProperty(layerId, 'visibility', is3d ? 'visible' : 'none');
        });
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
