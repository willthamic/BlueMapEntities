/*
 * BlueMapEntities: beacon beams at every distance.
 *
 * Installed and registered by the addon when beacon-beams-everywhere is on. Loads the map's beacon list
 * (bluemap-entities-beacon-beams.json in the map's assets) and draws each beam like the addon used to draw it into
 * the hires tiles: vanilla's solid and glow boxes, standing still, with the map's own hires materials. Unlike the
 * tiles, the beams are always in the scene, and like vanilla they get wider with distance so they stay visible.
 * Each beam fades out over its upper part (its own copies of the two materials, see fadeMaterial).
 */
(function () {
    "use strict";

    const ASSET = "bluemap-entities-beacon-beams.json";
    const SOLID_TEXTURE = "minecraft:entity/beacon/beacon_beam";
    const GLOW_TEXTURE = "bluemap-entities:entity/beacon/beacon_beam_glow";

    // vanilla BeaconRenderer
    const SOLID_RADIUS = 0.2;
    const GLOW_RADIUS = 0.25;
    const SOLID_TURN = -Math.PI / 4;
    const BEAM_SCALE_THRESHOLD = 96;
    // the top 80% of each beam fades out, instead of ending in a flat cut at the build limit
    const FADE_PART = 0.8;
    // the beam goes on past the build limit by half its height, so the fade has room to trail off
    const EXTRA_HEIGHT = 0.5;

    let three = null;   // classes borrowed from the webapp's own three.js
    let beams = [];     // meshes in the scene
    let loadId = 0;

    function start() {
        const app = window.bluemap;
        if (!app || !app.mapViewer) {
            setTimeout(start, 200);
            return;
        }
        const viewer = app.mapViewer;

        viewer.events.addEventListener("bluemapMapChanged", event => show(viewer, event.detail.map));
        viewer.events.addEventListener("bluemapRenderFrame", () => scale(viewer));
        if (viewer.map && viewer.map.isLoaded) show(viewer, viewer.map);
    }

    // the webapp bundles three.js without exposing it; take the classes from an object it already made
    function borrowThree(viewer) {
        if (three) return three;
        const mesh = viewer.skyboxScene.children.find(child => child.isMesh);
        const geometry = mesh.geometry;
        // the skybox is a SphereGeometry: walk up to plain BufferGeometry (isBufferGeometry is set per instance)
        let geometryClass = geometry.constructor;
        for (;;) {
            const parent = Object.getPrototypeOf(geometryClass.prototype).constructor;
            if (!new parent().isBufferGeometry) break;
            geometryClass = parent;
        }
        three = {
            Mesh: mesh.constructor,
            BufferGeometry: geometryClass,
            Float32BufferAttribute: geometry.getAttribute("position").constructor,
        };
        return three;
    }

    function clear(viewer) {
        for (const beam of beams) {
            viewer.markers.remove(beam);
            beam.geometry.dispose();
            for (const material of beam.material)
                if (material.userData.beamFade) material.dispose();
        }
        beams = [];
    }

    async function show(viewer, map) {
        const id = ++loadId;
        clear(viewer);

        let beacons, textures;
        try {
            [beacons, textures] = await Promise.all([
                fetchJson(map.data.mapDataRoot + "/assets/" + ASSET),
                fetchJson(map.data.texturesUrl),
            ]);
        } catch (error) {
            return; // no beacons on this map (yet)
        }
        if (id !== loadId || viewer.map !== map || !map.hiresMaterial) return;

        const textureList = Array.isArray(textures) ? textures : textures.textures;
        const solid = textureIndex(textureList, SOLID_TEXTURE);
        const glow = textureIndex(textureList, GLOW_TEXTURE);
        if (solid < 0 || glow < 0) return;

        const classes = borrowThree(viewer);
        for (const beacon of beacons.beacons || []) {
            const sections = beacon.sections.map(section => section.slice());
            const last = sections[sections.length - 1];
            if (last) last[1] += Math.round(sections.reduce((sum, section) => sum + section[1], 0) * EXTRA_HEIGHT);
            const height = sections.reduce((sum, section) => sum + section[1], 0);
            const materials = map.hiresMaterial.slice();
            for (const index of [solid, glow])
                materials[index] = fadeMaterial(map.hiresMaterial[index], height * (1 - FADE_PART), height);
            const mesh = new classes.Mesh(beamGeometry(classes, sections, solid, glow), materials);
            mesh.position.set(beacon.x + 0.5, beacon.y, beacon.z + 0.5);
            mesh.raycast = () => {}; // not clickable, clicks go to the map behind it
            mesh.frustumCulled = false;
            viewer.markers.add(mesh);
            beams.push(mesh);
        }
        scale(viewer);
    }

    // the hires material, with the beam fading out between two heights above the beacon
    function fadeMaterial(material, from, to) {
        const faded = new material.constructor({
            uniforms: {...material.uniforms, fadeFrom: {value: from}, fadeTo: {value: to}},
            vertexShader: material.vertexShader,
            fragmentShader: material.fragmentShader
                .replace("void main() {", "uniform float fadeFrom;\nuniform float fadeTo;\nvoid main() {")
                .replace("gl_FragColor = color;", "color.a *= 1.0 - smoothstep(fadeFrom, fadeTo, vPosition.y);\n\tgl_FragColor = color;"),
            transparent: true,
            depthWrite: false,
            depthTest: true,
            vertexColors: true,
            side: material.side,
        });
        faded.userData.beamFade = true;
        return faded;
    }

    async function fetchJson(url) {
        const response = await fetch(url, {cache: "no-cache"});
        if (!response.ok) throw new Error(url + ": " + response.status);
        const bytes = new Uint8Array(await response.arrayBuffer());
        // a .gz file the server didn't already unpack (gzip magic number)
        if (bytes[0] === 0x1f && bytes[1] === 0x8b) {
            const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
            return new Response(stream).json();
        }
        return JSON.parse(new TextDecoder().decode(bytes));
    }

    function textureIndex(textures, resourcePath) {
        const plain = resourcePath.replace(/^minecraft:/, "");
        return textures.findIndex(texture => {
            const path = String(texture.resourcePath);
            return path === resourcePath || path.replace(/^minecraft:/, "") === plain;
        });
    }

    // the addon's BeaconBeamRenderer geometry, centered on the beam's axis
    function beamGeometry(classes, sections, solidTexture, glowTexture) {
        const out = {position: [], normal: [], color: [], uv: [], ao: [], sunlight: [], blocklight: []};

        const cos = Math.cos(SOLID_TURN), sin = Math.sin(SOLID_TURN);
        const solid = [[0, SOLID_RADIUS], [SOLID_RADIUS, 0], [-SOLID_RADIUS, 0], [0, -SOLID_RADIUS]]
            .map(([x, z]) => [x * cos + z * sin, -x * sin + z * cos]);
        const g = GLOW_RADIUS;
        const glow = [[-g, -g], [g, -g], [-g, g], [g, g]];

        forEachSection(sections, (y0, y1, rgb) => sides(out, solid, y0, y1, rgb, false));
        const glowStart = out.ao.length;
        // vanilla draws the glow without culling, so the far side shows through it; the map culls back faces
        forEachSection(sections, (y0, y1, rgb) => sides(out, glow, y0, y1, rgb, true));
        const end = out.ao.length;

        const geometry = new classes.BufferGeometry();
        for (const [name, size] of [["position", 3], ["normal", 3], ["color", 3], ["uv", 2], ["ao", 1], ["sunlight", 1], ["blocklight", 1]]) {
            geometry.setAttribute(name, new classes.Float32BufferAttribute(new Float32Array(out[name]), size));
        }
        geometry.addGroup(0, glowStart, solidTexture);
        geometry.addGroup(glowStart, end - glowStart, glowTexture);
        geometry.computeBoundingSphere();
        return geometry;
    }

    function forEachSection(sections, consumer) {
        let y = 0;
        for (const [color, height] of sections) {
            const rgb = [(color >>> 16 & 0xFF) / 255, (color >>> 8 & 0xFF) / 255, (color & 0xFF) / 255];
            consumer(y, y + height, rgb);
            y += height;
        }
    }

    // vanilla renderPart's four faces of corners c1..c4: (c1, c2), (c4, c3), (c2, c4), (c3, c1)
    function sides(out, c, y0, y1, rgb, twoSided) {
        for (const [i, j] of [[0, 1], [3, 2], [1, 3], [2, 0]]) {
            side(out, c[i], c[j], y0, y1, rgb);
            if (twoSided) side(out, c[j], c[i], y0, y1, rgb);
        }
    }

    // vanilla renderQuad's vertex order, as the triangles (p0, p1, p2) and (p0, p2, p3), at full light
    function side(out, a, b, y0, y1, rgb) {
        const p = [[a[0], y1, a[1]], [a[0], y0, a[1]], [b[0], y0, b[1]], [b[0], y1, b[1]]];
        const uv = [[1, 0], [1, 1], [0, 1], [0, 0]];
        for (const triangle of [[0, 1, 2], [0, 2, 3]]) {
            const normal = surfaceNormal(p[triangle[0]], p[triangle[1]], p[triangle[2]]);
            for (const k of triangle) {
                out.position.push(...p[k]);
                out.normal.push(...normal);
                out.color.push(...rgb);
                out.uv.push(...uv[k]);
                out.ao.push(1);
                out.sunlight.push(15);
                out.blocklight.push(15);
            }
        }
    }

    function surfaceNormal(p1, p2, p3) {
        const ux = p2[0] - p1[0], uy = p2[1] - p1[1], uz = p2[2] - p1[2];
        const vx = p3[0] - p1[0], vy = p3[1] - p1[1], vz = p3[2] - p1[2];
        const nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        const length = Math.hypot(nx, ny, nz) || 1;
        return [nx / length, ny / length, nz / length];
    }

    // vanilla widens the beam with max(1, distance / 96) from the camera to the beacon. The map camera sits much
    // farther out than a player, so the beams widen only 75% as fast here
    function scale(viewer) {
        if (beams.length === 0) return;
        const camera = viewer.camera.position;
        for (const beam of beams) {
            const distance = camera.distanceTo(beam.position);
            const s = Math.max(1, distance / BEAM_SCALE_THRESHOLD * 0.75);
            beam.scale.set(s, 1, s);
        }
    }

    start();
})();
