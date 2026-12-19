/*
 * BlueMapEntities: live players as 3D models.
 *
 * Installed and registered by the addon when player-models is on. Hangs a model built from the player's skin under
 * each of the webapp's own player markers, so it moves with the marker's smoothed position and head rotation. The
 * skins are the ones BlueMap downloads when a player joins, saved by the addon to the map's assets/playerskins/. The
 * box geometry comes from the generator's player models (vanilla's layers), copied next to this script. The live
 * data only has position and head rotation, so walking, the body turn and the idle arm bob are estimated from
 * movement like vanilla's HumanoidModel does from the real entity.
 */
(function () {
    "use strict";

    const MODEL_URLS = {
        classic: "assets/bluemap-entities/player.json",
        slim: "assets/bluemap-entities/player_slim.json",
    };
    const PLAYER_SET = "bm-players";
    const SKIN_RETRY_MILLIS = 60 * 1000;

    // beyond this the model is only a few pixels and the head icon is the better marker
    const MODEL_DISTANCE = 250;
    // closer than this the model takes over from the head icon (the name stays)
    const ICON_DISTANCE = 50;

    // the webapp's player marker sits this far above the feet
    const MARKER_HEIGHT = 1.8;
    // vanilla PlayerRenderer scale
    const PLAYER_SCALE = 0.9375;
    // vanilla HumanoidModel part pivots in pixels above the feet, x in the generated models' frame (right arm at +x)
    const PIVOTS = {
        head: [0, 24, 0],
        body: [0, 24, 0],
        right_arm: [5, 22, 0],
        left_arm: [-5, 22, 0],
        right_leg: [1.9, 12, 0],
        left_leg: [-1.9, 12, 0],
    };
    // vanilla lets the head turn this far from the body before the body follows
    const MAX_HEAD_TURN = 50;

    // three.js constants (the webapp's bundle doesn't expose them)
    const NEAREST_FILTER = 1003;
    const DOUBLE_SIDE = 2;

    let three = null;
    let models = null;         // {classic, slim}: part name -> BufferGeometry, or null while loading
    let modelsLoading = null;
    const skins = new Map();   // skin url -> {texture, slim} | "loading" | {failed: time}
    const states = new WeakMap(); // player marker -> model state

    function start() {
        const app = window.bluemap;
        if (!app || !app.mapViewer) {
            setTimeout(start, 200);
            return;
        }
        const viewer = app.mapViewer;
        viewer.events.addEventListener("bluemapRenderFrame", event => frame(viewer, event.detail.delta));
    }

    // the webapp bundles three.js without exposing it; take the classes from objects it already made
    function borrowThree(viewer, map) {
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
        const material = map.hiresMaterial[0];
        three = {
            Object3D: Object.getPrototypeOf(mesh.constructor.prototype).constructor,
            Mesh: mesh.constructor,
            BufferGeometry: geometryClass,
            Float32BufferAttribute: geometry.getAttribute("position").constructor,
            ShaderMaterial: material.constructor,
            Texture: material.uniforms.textureImage.value.constructor,
        };
        return three;
    }

    function frame(viewer, deltaMillis) {
        const map = viewer.map;
        if (!map || !map.isLoaded || !map.hiresMaterial) return;
        const players = viewer.markers.markerSets.get(PLAYER_SET);
        if (!players || players.markers.size === 0) return;

        borrowThree(viewer, map);
        if (!models) {
            loadModels();
            return;
        }

        const dt = Math.min(deltaMillis / 1000, 0.25);
        let moving = false;
        for (const marker of players.markers.values()) {
            if (!marker.isPlayerMarker) continue;
            let state = states.get(marker);
            if (!state) {
                state = attach(marker, map);
                if (!state) continue;
                states.set(marker, state);
            }

            const distance = viewDistance(viewer, marker.position);
            state.root.visible = marker.visible && distance < MODEL_DISTANCE;
            if (marker.playerHeadElement)
                marker.playerHeadElement.style.display = state.root.visible && distance < ICON_DISTANCE ? "none" : "";
            if (state.root.visible) moving = animate(state, marker, dt) || moving;
            else rememberPosition(state, marker);
        }
        // the viewer slows to a few frames a second when nothing changes, too few for walking legs
        if (moving) viewer.redraw();
    }

    function viewDistance(viewer, position) {
        // the flat view fakes orthographic with a camera far away, there the zoom says how close the map is
        const controls = viewer.controlsManager;
        if (controls.ortho > 0.5) return controls.distance;
        return distanceToCameraPlane(position, viewer.camera);
    }

    // like the webapp's Marker.calculateDistanceToCameraPlane, which picks the player icon's size
    function distanceToCameraPlane(position, camera) {
        const e = camera.matrixWorld.elements;
        // the camera looks along its local -z, the third column of its world matrix
        return -((position.x - e[12]) * e[8] + (position.y - e[13]) * e[9] + (position.z - e[14]) * e[10]);
    }

    function attach(marker, map) {
        const url = map.data.mapDataRoot + "/assets/playerskins/" + marker.data.playerUuid + ".png";
        const skin = skins.get(url);
        if (skin === undefined || (skin.failed && Date.now() - skin.failed > SKIN_RETRY_MILLIS)) {
            skins.set(url, "loading");
            loadSkin(url).then(
                loaded => skins.set(url, loaded),
                () => skins.set(url, {failed: Date.now()})
            );
            return null;
        }
        if (skin === "loading" || skin.failed) return null;

        const material = new three.ShaderMaterial({
            uniforms: {
                ...map.hiresMaterial[0].uniforms,
                textureImage: {value: skin.texture},
                animationFrameHeight: {value: 1},
                animationFrameIndex: {value: 0},
                animationInterpolationFrameIndex: {value: 0},
                animationInterpolation: {value: 0},
            },
            vertexShader: map.hiresMaterial[0].vertexShader,
            fragmentShader: map.hiresMaterial[0].fragmentShader,
            transparent: false,
            depthWrite: true,
            depthTest: true,
            vertexColors: true,
            // vanilla draws player skins without culling, so the inside of the outer layer shows through its holes
            side: DOUBLE_SIDE,
        });

        const root = new three.Object3D();
        root.position.set(0, -MARKER_HEIGHT, 0);
        root.scale.setScalar(PLAYER_SCALE);
        const parts = {};
        for (const [name, geometry] of Object.entries(skin.slim ? models.slim : models.classic)) {
            const part = new three.Mesh(geometry, material);
            const pivot = PIVOTS[name] || [0, 0, 0];
            part.position.set(pivot[0] / 16, pivot[1] / 16, pivot[2] / 16);
            part.rotation.order = "ZYX"; // vanilla ModelPart.translateAndRotate
            part.raycast = () => {}; // not clickable, clicks go to the map behind it
            part.frustumCulled = false;
            root.add(part);
            parts[name] = part;
        }
        marker.add(root);
        marker.addEventListener("removed", () => material.dispose());

        const yaw = marker.data.rotation.yaw || 0;
        return {
            root, parts,
            bodyYaw: yaw,
            speed: 0,
            walk: 0,
            age: 0,
            lastX: marker.position.x,
            lastZ: marker.position.z,
        };
    }

    function rememberPosition(state, marker) {
        state.lastX = marker.position.x;
        state.lastZ = marker.position.z;
        state.speed = 0;
    }

    /** Poses the model for this frame, returns whether it's walking. */
    function animate(state, marker, dt) {
        const dx = marker.position.x - state.lastX;
        const dz = marker.position.z - state.lastZ;
        state.lastX = marker.position.x;
        state.lastZ = marker.position.z;
        const ticks = dt * 20;
        state.age += ticks;

        // vanilla WalkAnimationState: speed = blocks moved per tick * 4, at most 1. The marker eases into each new
        // position over a second, so the speed is smoothed more than vanilla's to keep the stride steady
        const distance = Math.hypot(dx, dz);
        const target = ticks > 0 ? Math.min(distance / ticks * 4, 1) : 0;
        state.speed += (target - state.speed) * (1 - Math.exp(-dt / 0.4));
        if (state.speed < 0.01 && target === 0) state.speed = 0;
        state.walk += state.speed * ticks;

        const headYaw = marker.data.rotation.yaw || 0;
        const pitch = marker.data.rotation.pitch || 0;

        // the body turns towards where the player walks (or away from it when walking backwards) and otherwise
        // only follows the head once it's turned too far
        if (state.speed > 0.1 && distance > 0) {
            let moveYaw = Math.atan2(-dx, dz) * 180 / Math.PI;
            if (Math.abs(wrapDegrees(moveYaw - headYaw)) > 95) moveYaw += 180;
            state.bodyYaw += wrapDegrees(moveYaw - state.bodyYaw) * (1 - Math.exp(-dt / 0.15));
        }
        const turn = wrapDegrees(headYaw - state.bodyYaw);
        if (turn > MAX_HEAD_TURN) state.bodyYaw = headYaw - MAX_HEAD_TURN;
        if (turn < -MAX_HEAD_TURN) state.bodyYaw = headYaw + MAX_HEAD_TURN;
        state.bodyYaw = wrapDegrees(state.bodyYaw);

        // facing south at yaw 0 like the game; the generated models face north
        state.root.rotation.y = (180 - state.bodyYaw) * Math.PI / 180;

        // vanilla HumanoidModel.setupAnim, x and y rotations negated for the generated models' frame
        const parts = state.parts;
        const swing = state.walk * 0.6662;
        const s = state.speed;
        const bobZ = Math.cos(state.age * 0.09) * 0.05 + 0.05;
        const bobX = Math.sin(state.age * 0.067) * 0.05;
        if (parts.head) {
            parts.head.rotation.y = -wrapDegrees(headYaw - state.bodyYaw) * Math.PI / 180;
            parts.head.rotation.x = -pitch * Math.PI / 180;
        }
        if (parts.right_arm) {
            parts.right_arm.rotation.x = -(Math.cos(swing + Math.PI) * s + bobX);
            parts.right_arm.rotation.z = bobZ;
        }
        if (parts.left_arm) {
            parts.left_arm.rotation.x = -(Math.cos(swing) * s - bobX);
            parts.left_arm.rotation.z = -bobZ;
        }
        if (parts.right_leg) parts.right_leg.rotation.x = -Math.cos(swing) * 1.4 * s;
        if (parts.left_leg) parts.left_leg.rotation.x = -Math.cos(swing + Math.PI) * 1.4 * s;

        return state.speed > 0;
    }

    function wrapDegrees(angle) {
        angle %= 360;
        if (angle >= 180) angle -= 360;
        if (angle < -180) angle += 360;
        return angle;
    }

    function loadModels() {
        if (modelsLoading) return;
        modelsLoading = Promise.all([fetchJson(MODEL_URLS.classic), fetchJson(MODEL_URLS.slim)])
            .then(([classic, slim]) => models = {classic: buildParts(classic), slim: buildParts(slim)})
            .catch(error => console.error("bluemap-entities: could not load the player models", error));
    }

    async function fetchJson(url) {
        const response = await fetch(url);
        if (!response.ok) throw new Error(url + ": " + response.status);
        return response.json();
    }

    // one geometry per part ("head" holds "head" and "head/hat"), positioned around the part's pivot in blocks
    function buildParts(model) {
        const textureSize = model.texture_size || [64, 64];
        const byPart = {};
        for (const element of model.elements) {
            const name = element.name.split("/")[0];
            (byPart[name] = byPart[name] || []).push(element);
        }

        const parts = {};
        for (const [name, elements] of Object.entries(byPart)) {
            const pivot = PIVOTS[name] || [0, 0, 0];
            const data = {position: [], normal: [], uv: []};
            for (const element of elements) {
                for (const [direction, face] of Object.entries(element.faces))
                    addFace(data, element.from, element.to, pivot, direction, face.uv, textureSize);
            }
            const count = data.position.length / 3;
            const geometry = new three.BufferGeometry();
            geometry.setAttribute("position", new three.Float32BufferAttribute(data.position, 3));
            geometry.setAttribute("normal", new three.Float32BufferAttribute(data.normal, 3));
            geometry.setAttribute("uv", new three.Float32BufferAttribute(data.uv, 2));
            geometry.setAttribute("color", new three.Float32BufferAttribute(new Array(count * 3).fill(1), 3));
            geometry.setAttribute("ao", new three.Float32BufferAttribute(new Array(count).fill(1), 1));
            // lit like open ground: full sky light, so it darkens at night with the terrain around it
            geometry.setAttribute("sunlight", new three.Float32BufferAttribute(new Array(count).fill(15), 1));
            geometry.setAttribute("blocklight", new three.Float32BufferAttribute(new Array(count).fill(0), 1));
            parts[name] = geometry;
        }
        return parts;
    }

    // corners top-left, top-right, bottom-right, bottom-left as seen from outside, like minecraft's block-model faces
    // (which is how the uv rectangle lands on them)
    function faceCorners(f, t, direction) {
        switch (direction) {
            case "north": return [[t[0], t[1], f[2]], [f[0], t[1], f[2]], [f[0], f[1], f[2]], [t[0], f[1], f[2]]];
            case "south": return [[f[0], t[1], t[2]], [t[0], t[1], t[2]], [t[0], f[1], t[2]], [f[0], f[1], t[2]]];
            case "east":  return [[t[0], t[1], t[2]], [t[0], t[1], f[2]], [t[0], f[1], f[2]], [t[0], f[1], t[2]]];
            case "west":  return [[f[0], t[1], f[2]], [f[0], t[1], t[2]], [f[0], f[1], t[2]], [f[0], f[1], f[2]]];
            case "up":    return [[f[0], t[1], f[2]], [t[0], t[1], f[2]], [t[0], t[1], t[2]], [f[0], t[1], t[2]]];
            case "down":  return [[f[0], f[1], t[2]], [t[0], f[1], t[2]], [t[0], f[1], f[2]], [f[0], f[1], f[2]]];
        }
        return null;
    }

    const NORMALS = {
        north: [0, 0, -1], south: [0, 0, 1], east: [1, 0, 0], west: [-1, 0, 0], up: [0, 1, 0], down: [0, -1, 0],
    };

    function addFace(data, from, to, pivot, direction, uv, textureSize) {
        const corners = faceCorners(from, to, direction);
        if (!corners || !uv) return;
        // block-model uvs are 0..16 across the whole texture
        const u1 = uv[0] / 16, v1 = uv[1] / 16, u2 = uv[2] / 16, v2 = uv[3] / 16;
        const uvs = [[u1, v1], [u2, v1], [u2, v2], [u1, v2]];
        for (const i of [0, 3, 2, 0, 2, 1]) {
            const corner = corners[i];
            data.position.push((corner[0] - pivot[0]) / 16, (corner[1] - pivot[1]) / 16, (corner[2] - pivot[2]) / 16);
            data.normal.push(...NORMALS[direction]);
            data.uv.push(uvs[i][0], uvs[i][1]);
        }
    }

    function loadSkin(url) {
        return new Promise((resolve, reject) => {
            const image = new Image();
            image.onload = () => {
                try {
                    resolve(prepareSkin(image));
                } catch (error) {
                    reject(error);
                }
            };
            image.onerror = reject;
            image.src = url;
        });
    }

    // vanilla SkinTextureDownloader.processLegacySkin: 64x32 skins get their left limbs mirrored from the right
    // ones, and the base layer is made opaque
    const LEGACY_COPIES = [
        [4, 16, 16, 32, 4, 4], [8, 16, 16, 32, 4, 4], [0, 20, 24, 32, 4, 12], [4, 20, 16, 32, 4, 12],
        [8, 20, 8, 32, 4, 12], [12, 20, 16, 32, 4, 12], [44, 16, -8, 32, 4, 4], [48, 16, -8, 32, 4, 4],
        [40, 20, 0, 32, 4, 12], [44, 20, -8, 32, 4, 12], [48, 20, -16, 32, 4, 12], [52, 20, -8, 32, 4, 12],
    ];
    const OPAQUE_AREAS = [[0, 0, 32, 16], [0, 16, 64, 32], [16, 48, 48, 64]];

    function prepareSkin(image) {
        const canvas = document.createElement("canvas");
        canvas.width = 64;
        canvas.height = 64;
        const context = canvas.getContext("2d", {willReadFrequently: true});
        context.drawImage(image, 0, 0, 64, image.naturalHeight === 32 ? 32 : 64);
        const pixels = context.getImageData(0, 0, 64, 64);
        const legacy = image.naturalHeight === 32;

        if (legacy) {
            for (const [x, y, offsetX, offsetY, width, height] of LEGACY_COPIES) {
                for (let dy = 0; dy < height; dy++) {
                    for (let dx = 0; dx < width; dx++) {
                        const from = ((y + dy) * 64 + x + width - 1 - dx) * 4;
                        const to = ((y + offsetY + dy) * 64 + x + offsetX + dx) * 4;
                        for (let c = 0; c < 4; c++) pixels.data[to + c] = pixels.data[from + c];
                    }
                }
            }
        }

        // the live data doesn't say which arm model a skin is for. Slim skins leave the last two columns of the
        // right arm's back (x 54..55, y 20..31) empty, classic ones paint them
        let slim = !legacy;
        for (let y = 20; y < 32 && slim; y++) {
            for (let x = 54; x < 56; x++) {
                if (pixels.data[(y * 64 + x) * 4 + 3] !== 0) slim = false;
            }
        }

        for (const [x1, y1, x2, y2] of OPAQUE_AREAS) {
            for (let y = y1; y < y2; y++) {
                for (let x = x1; x < x2; x++) pixels.data[(y * 64 + x) * 4 + 3] = 255;
            }
        }
        context.putImageData(pixels, 0, 0);

        const texture = new three.Texture(canvas);
        texture.magFilter = NEAREST_FILTER;
        texture.minFilter = NEAREST_FILTER;
        texture.generateMipmaps = false;
        texture.flipY = false;
        texture.needsUpdate = true;
        return {texture, slim};
    }

    start();
})();
