"use strict";

/*
 * Self-contained satellite globe for the supporters page.
 *
 * The map is a plain MapLibre GL instance (like the app's coverage page)
 * so no deck.gl overlay intercepts pointer events: panning and zooming stay
 * responsive. The orbit ring, gentle auto-rotation and click fireworks are
 * page-level decorative effects layered on top.
 */
(function () {
    const SUPPORTERS = Array.isArray(window.reittiSupporters) ? window.reittiSupporters : [];
    if (!SUPPORTERS.length) return;

    document.addEventListener('DOMContentLoaded', () => {
        const mapEl = document.getElementById('supporters-map');
        if (!mapEl || typeof maplibregl === 'undefined') return;

        const SPIN = { enabled: true, degreesPerSecond: 0.6, resumeAfterMs: 2600 };
        const ORBIT = { radiusFactor: 1.22, tilt: 0.36, speed: 0.07, frontAngle: Math.PI / 2 };

        const reduceMotion = matchMedia('(prefers-reduced-motion: reduce)').matches;
        const t = window.t || (k => k);
        const o = (k, fb) => { const s = t(k); return s.startsWith('??') || s === k ? fb : s; };

        const TIERS = ['waypoint', 'cartographer', 'atlas'];
        const tierSlug = tier => ((tier || '').trim().toLowerCase());
        function tierLabel(person) {
            const slug = tierSlug(person.tier);
            if (!slug) return null;
            return o('supporters.tier.' + slug, person.tier);
        }

        const located = SUPPORTERS.filter(s => Array.isArray(s.location) && s.location.length === 2
            && Number.isFinite(s.location[0]) && Number.isFinite(s.location[1]));
        const orbiting = SUPPORTERS.filter(s => !Array.isArray(s.location) || s.location.length !== 2);

        let records = [];
        let orbitRecords = [];
        let active = null;
        let activeFromMap = false;

        const card = document.getElementById('supporters-card');
        const orbitLayer = document.getElementById('orbit-layer');
        const orbitSvg = document.getElementById('orbit-svg');
        const orbitBack = document.getElementById('orbit-back');
        const orbitFront = document.getElementById('orbit-front');
        const maskCircle = document.getElementById('orbit-mask-circle');

        /* =====================================================================
           1) SATELLITE GLOBE MAP (plain MapLibre, no deck overlay)
           Style + tiles come through the app (proxied), like coverage.js.
           ===================================================================== */
        let activeMapStyle = null;
        try {
            if (typeof MapRenderer !== 'undefined') {
                activeMapStyle = MapRenderer.getMapStyle(MapRenderer.getActiveMapStyleId())
                    || MapRenderer.getMapStyle(MapRenderer.getDefaultMapStyleId());
            }
        } catch (e) { /* fall back below */ }
        const capabilities = (activeMapStyle && activeMapStyle.capabilities) || {};

        let styleValue = null;
        try {
            if (activeMapStyle) styleValue = MapRenderer.getMapStyleValue(activeMapStyle);
        } catch (e) { /* styleValue stays null */ }

        let fallbackUsed = false;
        if (!styleValue) {
            fallbackUsed = true;
            styleValue = {
                version: 8,
                sources: {
                    esri: {
                        type: 'raster',
                        tiles: ['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}'],
                        tileSize: 256,
                        maxzoom: 18
                    }
                },
                layers: [
                    { id: 'bg', type: 'background', paint: { 'background-color': '#0a1424' } },
                    { id: 'satellite', type: 'raster', source: 'esri',
                        paint: { 'raster-opacity': 0.92, 'raster-saturation': -0.12, 'raster-contrast': 0.06 } }
                ]
            };
        }

        const map = new maplibregl.Map({
            container: 'supporters-map',
            style: styleValue,
            center: [12, 32],
            zoom: 1.6,
            pitch: 0,
            bearing: 0,
            maxPitch: 0,
            renderWorldCopies: false,
            attributionControl: false,
            dragPan: true,
            scrollZoom: true,
            touchZoomRotate: true
        });
        map.addControl(new maplibregl.AttributionControl({ compact: true }), 'bottom-right');
        map.on('dragstart', () => { interacting = true; });
        map.on('dragend', () => { interacting = false; lastInteraction = performance.now(); });

        function applySatelliteView() {
            try {
                if (!reduceMotion) map.setProjection({ type: 'globe' });
                map.setSky({
                    'sky-color': '#0a1424',
                    'horizon-color': '#c9b48d',
                    'fog-color': '#0a1424',
                    'sky-horizon-blend': 0.55,
                    'horizon-fog-blend': 0.55
                });
            } catch (e) { /* decorative */ }

            try {
                const style = map.getStyle();
                const satelliteId = capabilities.satelliteLayerId;
                const satelliteLayerIds = new Set(
                    satelliteId ? [satelliteId] : []
                );
                (style.layers || []).forEach(layer => {
                    if (satelliteLayerIds.has(layer.id)
                        || (fallbackUsed && (layer.id === 'bg' || layer.id === 'satellite'))) {
                        if (layer.type === 'raster') {
                            map.setLayoutProperty(layer.id, 'visibility', 'visible');
                            map.setPaintProperty(layer.id, 'raster-opacity', 1);
                        }
                        return;
                    }
                    // hide everything else (fills, lines, buildings, labels)
                    try {
                        map.setLayoutProperty(layer.id, 'visibility', 'none');
                    } catch (e) { /* not a toggleable layer */ }
                });
            } catch (e) { /* optional */ }

            try {
                (capabilities.building3dLayerIds || []).forEach(id => {
                    if (map.getLayer(id)) map.setLayoutProperty(id, 'visibility', 'none');
                });
            } catch (e) { /* optional */ }

            try {
                if (map.getTerrain()) map.setTerrain(null);
            } catch (e) { /* optional */ }
        }

        /* =====================================================================
           2) DOM helpers (avatars, list rows)
           ===================================================================== */
        function avatarEl(person, opts) {
            opts = opts || {};
            const el = document.createElement('span');
            const tier = tierSlug(person.tier);
            el.className = 'avatar-marker' + (opts.small ? ' small' : '') + (opts.dashed ? ' dashed' : '')
                + (TIERS.includes(tier) ? ' tier-' + tier : '');
            if (person.avatarUrl) {
                const img = document.createElement('img');
                img.className = 'avatar-marker-img';
                img.alt = '';
                img.loading = 'lazy';
                img.addEventListener('error', () => img.remove(), { once: true });
                img.src = person.avatarUrl;
                el.appendChild(img);
            } else {
                const span = document.createElement('span');
                span.className = 'avatar-marker-initials';
                const initials = person.initials;
                if (initials) span.textContent = initials;
                el.appendChild(span);
            }
            return el;
        }

        function groupLabel(text, n) {
            const d = document.createElement('div');
            d.className = 'supporters-group';
            const s = document.createElement('span');
            s.textContent = text;
            const b = document.createElement('b');
            b.textContent = n;
            d.appendChild(s);
            d.appendChild(b);
            return d;
        }

        function rowEl(person, inOrbit) {
            const r = document.createElement('button');
            r.type = 'button';
            r.className = 'supporters-row';
            r.dataset.supporterId = person.name;
            const meta = document.createElement('span');
            meta.className = 'supporters-row-meta';
            const name = document.createElement('span');
            name.className = 'supporters-row-name';
            name.textContent = person.name;
            const where = document.createElement('span');
            where.className = 'supporters-row-where';
            where.textContent = inOrbit ? '◌ ' + o('supporters.inorbit', 'In orbit') : `${person.city}, ${person.country}`;
            meta.appendChild(name);
            meta.appendChild(where);
            r.appendChild(avatarEl(person, { small: true, dashed: inOrbit }));
            r.appendChild(meta);
            r.addEventListener('click', () => {
                const rec = records.find(x => x.person === person);
                if (rec) {
                    focusSupporter(rec);
                    openCard(rec, false);
                }
            });
            return r;
        }

        /* =====================================================================
           3) Build supporters: map markers + orbit avatars + list
           ===================================================================== */
        function buildSupporters() {
            const list = document.getElementById('supporters-list');
            list.appendChild(groupLabel(o('supporters.onmap', 'On the map'), located.length));

            located.forEach(p => {
                const row = rowEl(p, false);
                const marker = document.createElement('div');
                marker.className = 'supporters-map-marker';
                marker.appendChild(avatarEl(p));

                const maplibreMarker = new maplibregl.Marker({ element: marker, anchor: 'center' })
                    .setLngLat(p.location)
                    .addTo(map);

                const rec = { person: p, row, anchorEl: marker, anchorMode: 'map', inOrbit: false, maplibreMarker };
                records.push(rec);

                marker.addEventListener('click', e => { e.stopPropagation(); openCard(rec, true); });
                row.addEventListener('click', () => openCard(rec, false));
                list.appendChild(row);
            });

            if (orbiting.length) {
                list.appendChild(groupLabel(o('supporters.orbit', 'In orbit'), orbiting.length));
                orbiting.forEach((p, i) => {
                    const row = rowEl(p, true);
                    const pin = avatarEl(p, { dashed: true });
                    pin.classList.add('orbit-avatar');
                    orbitLayer.appendChild(pin);

                    const rec = {
                        person: p, row, anchorEl: pin, anchorMode: 'orbit',
                        inOrbit: true,
                        baseTheta: (i / orbiting.length) * Math.PI * 2 + 0.4,
                        x: 0, y: 0, visible: false
                    };
                    orbitRecords.push(rec);
                    records.push(rec);

                    pin.addEventListener('click', e => { e.stopPropagation(); openCard(rec, false); });
                    pin.addEventListener('mouseenter', () => { orbitHover = true; });
                    pin.addEventListener('mouseleave', () => { orbitHover = false; });
                    row.addEventListener('click', () => openCard(rec, false));
                    list.appendChild(row);
                });
            }

            document.getElementById('supporters-count').textContent = String(SUPPORTERS.length).padStart(2, '0');
            document.getElementById('st-total').textContent = SUPPORTERS.length;
            document.getElementById('st-countries').textContent = new Set(located.map(s => s.country)).size;
            document.getElementById('st-orbit').textContent = orbiting.length;
        }

        /* =====================================================================
           4) Orbit ring — ellipse measured from MapLibre's projection each frame
           ===================================================================== */
        function globeMetrics() {
            const c = map.getCenter();
            const cPx = map.project(c);
            const limbLng = ((c.lng + 90 + 540) % 360) - 180;
            const lPx = map.project([limbLng, 0]);
            let r = Math.hypot(lPx.x - cPx.x, lPx.y - cPx.y);
            if (!Number.isFinite(r) || r < 40 || r > Math.max(innerWidth, innerHeight)) {
                r = Math.min(innerWidth, innerHeight) * 0.34;
            }
            return { cx: cPx.x, cy: cPx.y, r };
        }

        const wrapPi = a => Math.atan2(Math.sin(a), Math.cos(a));
        let orbitAngle = 0;
        let orbitTarget = null;
        let orbitHover = false;
        let lastOrbitT = performance.now();

        function lockOrbitTo(rec) {
            const currentTheta = rec.baseTheta + orbitAngle;
            orbitTarget = orbitAngle + wrapPi(ORBIT.frontAngle - currentTheta);
        }

        function focusSupporter(rec) {
            if (!rec.inOrbit && Array.isArray(rec.person.location)) {
                try {
                    map.flyTo({ center: rec.person.location, zoom: Math.max(map.getZoom(), 4), duration: 900 });
                } catch (e) { /* optional */ }
            } else if (rec.inOrbit) {
                lockOrbitTo(rec);
            }
        }

        function arcPath(cx, cy, rx, ry, a0, a1) {
            const steps = 48;
            let d = '';
            for (let i = 0; i <= steps; i++) {
                const a = a0 + (a1 - a0) * (i / steps);
                d += (i ? 'L' : 'M') + (cx + Math.cos(a) * rx).toFixed(1) + ' ' +
                    (cy + Math.sin(a) * ry).toFixed(1);
            }
            return d;
        }

        function updateOrbit(now) {
            if (!orbitRecords.length) return;
            const dt = Math.min(0.05, (now - lastOrbitT) / 1000);
            lastOrbitT = now;

            if (orbitTarget !== null) {
                const d = wrapPi(orbitTarget - orbitAngle);
                orbitAngle += d * 0.07;
                if (Math.abs(d) < 0.002) orbitAngle = orbitTarget;
            } else if (!reduceMotion && !orbitHover) {
                orbitAngle += ORBIT.speed * dt;
            }

            const { cx, cy, r } = globeMetrics();
            const rx = r * ORBIT.radiusFactor;
            const ry = rx * ORBIT.tilt;

            if (orbitSvg) {
                orbitSvg.setAttribute('viewBox', `0 0 ${innerWidth} ${innerHeight}`);
                orbitBack.setAttribute('d', arcPath(cx, cy, rx, ry, Math.PI, Math.PI * 2));
                orbitFront.setAttribute('d', arcPath(cx, cy, rx, ry, 0, Math.PI));
                maskCircle.setAttribute('cx', cx);
                maskCircle.setAttribute('cy', cy);
                maskCircle.setAttribute('r', r * 0.995);
            }

            orbitRecords.forEach(rec => {
                const theta = rec.baseTheta + orbitAngle;
                const depth = Math.sin(theta);
                const x = cx + Math.cos(theta) * rx;
                const y = cy + depth * ry;

                const insideDisc = ((x - cx) ** 2 + (y - cy) ** 2) < (r * 0.995) ** 2;
                const occluded = depth < 0 && insideDisc;
                rec.visible = !occluded;
                rec.x = x;
                rec.y = y;

                const scale = 0.72 + ((depth + 1) / 2) * 0.38;
                rec.anchorEl.style.transform =
                    `translate(-50%,-50%) translate(${x.toFixed(1)}px,${y.toFixed(1)}px) scale(${scale.toFixed(3)})`;
                rec.anchorEl.style.opacity = occluded ? 0 : (depth < 0 ? 0.6 : 1);
                rec.anchorEl.style.pointerEvents = occluded ? 'none' : 'auto';
                rec.anchorEl.style.zIndex = depth > 0 ? '6' : '4';
            });

            if (active && active.inOrbit) {
                if (active.visible) {
                    card.style.visibility = 'visible';
                    placeCardAt(active.anchorEl);
                } else {
                    card.style.visibility = 'hidden';
                }
            }
        }

        /* =====================================================================
           5) Card positioning + click fireworks
           ===================================================================== */
        function placeCardAt(anchorEl) {
            const r = anchorEl.getBoundingClientRect();
            const w = card.offsetWidth, h = card.offsetHeight, gap = 12;
            let left = r.left + r.width / 2 - w / 2;
            let top = r.top - h - gap;
            if (top < gap) top = r.bottom + gap;
            left = Math.max(gap, Math.min(left, innerWidth - w - gap));
            top = Math.max(gap, Math.min(top, innerHeight - h - gap));
            card.style.left = left + 'px';
            card.style.top = top + 'px';
        }

        function openCard(rec, fromMap) {
            if (!rec) return;
            active = rec;
            activeFromMap = fromMap;
            const p = rec.person;
            records.forEach(x => {
                x.row.classList.toggle('selected', x === rec);
                if (x.inOrbit) x.anchorEl.classList.toggle('selected', x === rec);
            });

            if (rec.inOrbit) lockOrbitTo(rec);

            const inOrbit = rec.inOrbit;
            const note = p.note
                ? `<p class="supporters-card-note">“${p.note}”</p>`
                : (inOrbit ? `<p class="supporters-card-note soft">${o('supporters.noshare', 'Chose not to share a location — supporting from wherever they are.')}</p>` : '');
            const links = (p.links || []).map(l =>
                `<a href="${l.url}" target="_blank" rel="noopener noreferrer">${l.label} ↗</a>`).join('');

            card.innerHTML = `
                <button class="supporters-card-close" aria-label="Close">✕</button>
                <div class="supporters-card-head">
                    ${p.avatarUrl
                    ? `<span class="supporters-card-avatar"><img src="${p.avatarUrl}" alt="" onerror="this.remove()"></span>`
                    : `<span class="supporters-card-avatar initials">${p.initials || ''}</span>`}
                    <div>
                        <h2></h2>
                        <p class="supporters-card-loc">${inOrbit ? o('supporters.inorbit', 'In orbit') : `${p.city} · ${p.country}`}</p>
                    </div>
                </div>
                ${p.since ? `<span class="supporters-card-since">${o('supporters.since', 'Supporter since')} ${p.since}</span>` : ''}
                ${tierLabel(p) ? `<span class="supporters-card-tier">${tierLabel(p)}</span>` : ''}
                ${note}
                ${links ? `<div class="supporters-card-links">${links}</div>` : ''}
                <p class="supporters-card-foot">${o('supporters.thanks', 'Thank you')}, ${p.name.split(' ')[0]}</p>`;
            card.querySelector('h2').textContent = p.name;
            card.querySelector('.supporters-card-close').addEventListener('click', closeCard);

            card.classList.add('open');
            card.setAttribute('aria-hidden', 'false');
            requestAnimationFrame(() => {
                placeCardAt(rec.anchorEl);
                launchFireworks(rec.anchorEl);
            });
        }

        function closeCard() {
            active = null;
            activeFromMap = false;
            orbitTarget = null;
            card.classList.remove('open');
            card.setAttribute('aria-hidden', 'true');
            records.forEach(x => {
                x.row.classList.remove('selected');
                if (x.inOrbit) x.anchorEl.classList.remove('selected');
            });
        }

        /* =====================================================================
           6) Fireworks — canvas particle system
           ===================================================================== */
        const fx = document.getElementById('supporters-fx');
        const fxCtx = fx.getContext('2d');
        let fxParticles = [];
        let fxRings = [];
        let fxRunning = false;
        let fxTimers = [];

        function fxResize() {
            const dpr = Math.min(devicePixelRatio || 1, 2);
            fx.width = innerWidth * dpr;
            fx.height = innerHeight * dpr;
            fxCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
        }
        fxResize();
        addEventListener('resize', fxResize);

        const FX_COLORS = ['#fff4da', '#ffe9b8', '#f2d39c', '#dfb86d', '#ffffff', '#ffd9a0'];

        function burstAt(x, y, count, power) {
            for (let i = 0; i < count; i++) {
                const a = Math.random() * Math.PI * 2;
                const v = (0.25 + Math.random() * 0.75) * power;
                fxParticles.push({
                    x, y, px: x, py: y,
                    vx: Math.cos(a) * v, vy: Math.sin(a) * v - power * 0.18,
                    life: 1, decay: 0.008 + Math.random() * 0.012,
                    size: 1 + Math.random() * 1.8,
                    color: FX_COLORS[(Math.random() * FX_COLORS.length) | 0]
                });
            }
        }
        function ringAt(x, y, maxR) {
            fxRings.push({ x, y, r: 4, maxR, life: 1 });
        }

        function launchFireworks(anchorEl) {
            fxTimers.forEach(clearTimeout);
            fxTimers = [];
            if (reduceMotion || !anchorEl) return;

            const r = anchorEl.getBoundingClientRect();
            const cx = r.left + r.width / 2;
            const cy = r.top + r.height / 2;

            const shots = [
                { delay: 0, dx: 0, dy: 0, n: 42, p: 5.4, ring: 90 },
                { delay: 150, dx: -72, dy: -38, n: 30, p: 4.6, ring: 0 },
                { delay: 310, dx: 76, dy: -26, n: 30, p: 4.6, ring: 70 },
                { delay: 500, dx: -34, dy: -78, n: 26, p: 4.0, ring: 0 },
                { delay: 680, dx: 42, dy: -64, n: 34, p: 4.8, ring: 60 }
            ];
            shots.forEach(s => {
                fxTimers.push(setTimeout(() => {
                    burstAt(cx + s.dx, cy + s.dy, s.n, s.p);
                    if (s.ring) ringAt(cx + s.dx, cy + s.dy, s.ring);
                    startFx();
                }, s.delay));
            });
        }

        function startFx() {
            if (fxRunning) return;
            fxRunning = true;
            requestAnimationFrame(fxLoop);
        }
        function fxLoop() {
            fxCtx.clearRect(0, 0, innerWidth, innerHeight);
            fxCtx.globalCompositeOperation = 'lighter';

            fxParticles = fxParticles.filter(p => p.life > 0);
            fxParticles.forEach(p => {
                p.px = p.x;
                p.py = p.y;
                p.x += p.vx;
                p.y += p.vy;
                p.vx *= 0.985;
                p.vy = p.vy * 0.985 + 0.045;
                p.life -= p.decay;
                fxCtx.globalAlpha = Math.max(p.life, 0);
                fxCtx.strokeStyle = p.color;
                fxCtx.lineWidth = p.size;
                fxCtx.beginPath();
                fxCtx.moveTo(p.px, p.py);
                fxCtx.lineTo(p.x, p.y);
                fxCtx.stroke();
            });

            fxRings = fxRings.filter(r => r.life > 0);
            fxRings.forEach(r => {
                r.r += (r.maxR - r.r) * 0.09;
                r.life -= 0.022;
                fxCtx.globalAlpha = Math.max(r.life, 0) * 0.55;
                fxCtx.strokeStyle = '#f2d39c';
                fxCtx.lineWidth = 1.4;
                fxCtx.beginPath();
                fxCtx.arc(r.x, r.y, r.r, 0, Math.PI * 2);
                fxCtx.stroke();
            });

            fxCtx.globalAlpha = 1;
            if (fxParticles.length || fxRings.length) requestAnimationFrame(fxLoop);
            else {
                fxRunning = false;
                fxCtx.clearRect(0, 0, innerWidth, innerHeight);
            }
        }

        /* =====================================================================
           7) Gentle auto-rotation — the drag fix
           ===================================================================== */
        let pointerDown = false;
        let interacting = false;
        let lastInteraction = performance.now();
        let lastFrame = performance.now();

        window.addEventListener('pointerdown', () => {
            pointerDown = true;
            interacting = true;
            lastInteraction = performance.now();
        }, { capture: true, passive: true });

        window.addEventListener('pointerup', () => {
            pointerDown = false;
            interacting = false;
            lastInteraction = performance.now();
        }, { capture: true, passive: true });

        window.addEventListener('pointercancel', () => {
            pointerDown = false;
            interacting = false;
            lastInteraction = performance.now();
        }, { capture: true, passive: true });

        map.on('movestart', () => { if (activeFromMap && !pointerDown) closeCard(); });

        function loop(now) {
            requestAnimationFrame(loop);

            const dt = Math.min(0.05, (now - lastFrame) / 1000);
            lastFrame = now;

            updateOrbit(now);

            if (!SPIN.enabled || reduceMotion || document.hidden) return;
            if (pointerDown || interacting) return;
            if (active) return;
            if (now - lastInteraction < SPIN.resumeAfterMs) return;

            const c = map.getCenter();
            let lng = c.lng + SPIN.degreesPerSecond * dt;
            if (lng > 180) lng -= 360;
            map.jumpTo({ center: [lng, c.lat] });
        }

        /* =====================================================================
           8) Wire up
           ===================================================================== */
        map.on('load', () => {
            mapEl.classList.add('is-loaded');
            applySatelliteView();

            if (located.length) {
                const bounds = new maplibregl.LngLatBounds();
                located.forEach(p => bounds.extend(p.location));
                map.fitBounds(bounds, { padding: 90, maxZoom: 3, duration: 0 });
            }
            buildSupporters();
            requestAnimationFrame(loop);
        });

        map.on('click', () => closeCard());
        document.addEventListener('keydown', e => { if (e.key === 'Escape') closeCard(); });
        addEventListener('resize', () => { if (active) placeCardAt(active.anchorEl); });
    });
})();