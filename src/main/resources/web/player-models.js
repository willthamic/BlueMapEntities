/*
 * BlueMapEntities: live players as 3D models.
 *
 * Installed and registered by the addon when player-models is on. Hangs a model built from the player's skin under
 * each of the webapp's own player markers, so it moves with the marker's smoothed position and head rotation. The
 * skins are the ones BlueMap downloads when a player joins, saved by the addon to the map's assets/playerskins/. The
 * box geometry comes from the generator's player models (vanilla's layers), copied next to this script. The live
 * data only has position and head rotation, so walking, the body turn and the idle arm bob are estimated from
 * movement like vanilla's HumanoidModel does from the real entity. On Paper the addon also writes each player's pose
 * (gliding, swimming, crawling, sneaking, riptide, riding), whether they wear an elytra, and their armor to
 * player-poses.json, along with the items in their hands. Armor uses the armor stands' shapes (player-armor.json),
 * held items the shapes the addon bakes per item (held/<namespace>/<item>.json), both with the map's own textures.
 *
 * Off by default: a switch in the map's settings menu turns it on per viewer (needs a BlueMap with the addon-switch
 * hook, appState.addonSwitches). Until it's on, nothing is fetched and the head markers are untouched.
 */
(function () {
    "use strict";

    // the addon registers this script with a ?v= hash of its files; passing it on keeps browsers from mixing a new
    // script with cached old files
    const VERSION = document.currentScript ? new URL(document.currentScript.src).search : "";
    const MODEL_URLS = {
        classic: "assets/bluemap-entities/player.json" + VERSION,
        slim: "assets/bluemap-entities/player_slim.json" + VERSION,
    };
    const POSES_URL = "assets/bluemap-entities/player-poses.json";
    const ELYTRA_URL = "assets/bluemap-entities/elytra.png" + VERSION;
    const ARMOR_URL = "assets/bluemap-entities/player-armor.json" + VERSION;
    // rewritten by the server when it starts, so revalidated instead of versioned
    const HELD_URL = "assets/bluemap-entities/held/";
    const ARMOR_LAYERS = {head: "humanoid", chest: "humanoid", legs: "humanoid_leggings", feet: "humanoid"};
    const SETTING_KEY = "bluemap-entities-player-models";
    const SWITCH_LABEL = "3D players (beta)";
    const PLAYER_SET = "bm-players";
    const POSES_INTERVAL_MILLIS = 1000;
    const SKIN_RETRY_MILLIS = 60 * 1000;

    // on-screen model height in pixels: below the first it isn't drawn, above the second it replaces the head icon
    // (the name stays). The icon comes back a bit below that, so it doesn't flicker while the view moves
    const MODEL_MIN_PIXELS = 4;
    const ICON_HIDE_PIXELS = 56;
    const ICON_SHOW_PIXELS = 44;
    const MODEL_HEIGHT = 1.8;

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
        // vanilla ElytraModel on the WingsLayer's 1/8 block push backwards
        left_wing: [-5, 24, 2],
        right_wing: [5, 24, 2],
    };
    // vanilla ElytraModel boxes (texOffs 22 0, 10x20x2, grown by 1, the right one mirrored) in the generated frame:
    // x and y of vanilla's model space negated, relative to the pivot
    const WING_BOXES = {
        left_wing: {from: [-1, -21, -1], to: [11, 1, 3], mirror: false},
        right_wing: {from: [-11, -21, -1], to: [1, 1, 3], mirror: true},
    };
    // the generator's face layout for a vanilla box at texOffs 22 0 sized 10 20 2, in pixels of the 64x32 texture
    const WING_UVS = {
        up: [34, 2, 24, 0], down: [44, 0, 34, 2], east: [22, 2, 24, 22],
        north: [24, 2, 34, 22], west: [34, 2, 36, 22], south: [36, 2, 46, 22],
    };
    // vanilla lets the head turn this far from the body before the body follows
    const MAX_HEAD_TURN = 50;

    // three.js constants (the webapp's bundle doesn't expose them)
    const NEAREST_FILTER = 1003;
    const DOUBLE_SIDE = 2;

    let three = null;
    let models = null;         // {classic, slim, wings}: part name -> BufferGeometry, or null while loading
    let modelsLoading = null;
    let elytraTexture = null;
    let armorData = null;      // player-armor.json with built geometry per slot and limb
    const textureIndices = new Map(); // map textures url -> Promise of resource path -> material index
    const heldShapes = new Map(); // item id -> Promise of its baked shape (null when it can't be drawn)
    let poses = {};            // player uuid -> {pose, riding, elytra} from the server
    let posesLoadedAt = 0;
    let posesLoading = false;
    let enabled = false;
    const skins = new Map();   // skin url -> {texture, slim} | "loading" | {failed: time}
    const states = new WeakMap(); // player marker -> model state

    function start() {
        const app = window.bluemap;
        if (!app || !app.mapViewer) {
            setTimeout(start, 200);
            return;
        }
        const viewer = app.mapViewer;

        try {
            enabled = localStorage.getItem(SETTING_KEY) === "true";
        } catch (error) {
            enabled = false;
        }
        const switches = app.appState && app.appState.addonSwitches;
        if (Array.isArray(switches)) {
            switches.push({
                id: SETTING_KEY,
                label: SWITCH_LABEL,
                on: enabled,
                onChange: on => {
                    enabled = on;
                    try {
                        localStorage.setItem(SETTING_KEY, String(on));
                    } catch (error) {
                        // private browsing: the switch still works for this visit
                    }
                    if (!on) detachAll(viewer);
                    viewer.redraw();
                },
            });
        } else {
            // this BlueMap has no place for the switch, so the models stay off
            enabled = false;
        }

        viewer.events.addEventListener("bluemapRenderFrame", event => {
            if (enabled) frame(viewer, event.detail.delta);
        });
    }

    function detachAll(viewer) {
        const players = viewer.markers.markerSets.get(PLAYER_SET);
        if (!players) return;
        for (const marker of players.markers.values()) {
            const state = states.get(marker);
            if (!state) continue;
            marker.remove(state.root);
            state.material.dispose();
            if (marker.playerHeadElement) marker.playerHeadElement.style.display = "";
            states.delete(marker);
        }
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
            Matrix4: mesh.matrix.constructor,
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
        loadPoses();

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

            const pixels = screenHeight(viewer, marker.position, MODEL_HEIGHT);
            state.root.visible = marker.visible && pixels > MODEL_MIN_PIXELS;
            state.iconHidden = state.root.visible && pixels > (state.iconHidden ? ICON_SHOW_PIXELS : ICON_HIDE_PIXELS);
            if (marker.playerHeadElement) marker.playerHeadElement.style.display = state.iconHidden ? "none" : "";
            if (state.root.visible) {
                updateArmor(state, poses[marker.data.playerUuid] || {}, map);
                updateHeld(viewer, state, poses[marker.data.playerUuid] || {}, map);
                moving = animate(state, marker, dt) || moving;
            }
            else rememberPosition(state, marker);
        }
        // the viewer slows to a few frames a second when nothing changes, too few for walking legs
        if (moving) viewer.redraw();
    }

    /** How many pixels tall something this many blocks high at the position shows up. */
    function screenHeight(viewer, position, blocks) {
        const camera = viewer.camera;
        // the flat view fakes orthographic with a camera far away, there the zoom says how much of the map shows
        const controls = viewer.controlsManager;
        const distance = controls.ortho > 0.5 ? controls.distance : distanceToCameraPlane(position, camera);
        if (distance <= 0) return 0;
        const visible = 2 * distance * Math.tan(camera.fov * Math.PI / 360);
        return blocks / visible * viewer.renderer.domElement.clientHeight;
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

        const material = makeMaterial(map, skin.texture);

        // vanilla's pose stack for a player: render offset, body yaw, tilt (gliding, swimming), riptide spin, the
        // swimming shift, then the model scaled
        const root = new three.Object3D();
        root.position.set(0, -MARKER_HEIGHT, 0);
        const tilt = new three.Object3D();
        const spin = new three.Object3D();
        const body = new three.Object3D();
        body.scale.setScalar(PLAYER_SCALE);
        root.add(tilt);
        tilt.add(spin);
        spin.add(body);

        const parts = {};
        const addPart = (name, geometry, partMaterial) => {
            const part = new three.Mesh(geometry, partMaterial);
            part.rotation.order = "ZYX"; // vanilla ModelPart.translateAndRotate
            part.raycast = () => {}; // not clickable, clicks go to the map behind it
            part.frustumCulled = false;
            body.add(part);
            parts[name] = part;
        };
        for (const [name, geometry] of Object.entries(skin.slim ? models.slim : models.classic))
            addPart(name, geometry, material);

        let wingMaterial = null;
        if (elytraTexture) {
            wingMaterial = makeMaterial(map, elytraTexture);
            for (const [name, geometry] of Object.entries(models.wings)) addPart(name, geometry, wingMaterial);
        }
        marker.add(root);
        marker.addEventListener("removed", () => {
            material.dispose();
            if (wingMaterial) wingMaterial.dispose();
        });

        const yaw = marker.data.rotation.yaw || 0;
        return {
            root, tilt, spin, body, parts, material,
            slim: skin.slim,
            iconHidden: false,
            armorKey: null,
            armorLoad: 0,
            armorMeshes: [],
            held: {right: {id: null, group: null, load: 0}, left: {id: null, group: null, load: 0}},
            bodyYaw: yaw,
            speed: 0,
            walk: 0,
            age: 0,
            swimAmount: 0,
            glideTicks: 0,
            wingX: 0.2617994, wingY: 0, wingZ: -0.2617994,
            velocity: [0, 0, 0],
            lastX: marker.position.x,
            lastY: marker.position.y,
            lastZ: marker.position.z,
        };
    }

    function makeMaterial(map, texture) {
        return new three.ShaderMaterial({
            uniforms: {
                ...map.hiresMaterial[0].uniforms,
                textureImage: {value: texture},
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
    }

    function rememberPosition(state, marker) {
        state.lastX = marker.position.x;
        state.lastY = marker.position.y;
        state.lastZ = marker.position.z;
        state.speed = 0;
    }

    /** Poses the model for this frame, returns whether it's moving. */
    function animate(state, marker, dt) {
        const dx = marker.position.x - state.lastX;
        const dy = marker.position.y - state.lastY;
        const dz = marker.position.z - state.lastZ;
        state.lastX = marker.position.x;
        state.lastY = marker.position.y;
        state.lastZ = marker.position.z;
        const ticks = dt * 20;
        state.age += ticks;

        const info = poses[marker.data.playerUuid] || {};
        const pose = info.pose;
        const gliding = pose === "glide";
        const riptide = pose === "riptide";
        const swimPose = pose === "swim" || pose === "crawl";
        const sneaking = pose === "sneak";
        const riding = !!info.riding;

        // blocks per tick, smoothed: the marker eases into each new position over a second
        const smooth = 1 - Math.exp(-dt / 0.4);
        if (ticks > 0) {
            for (const [i, d] of [dx, dy, dz].entries())
                state.velocity[i] += (d / ticks - state.velocity[i]) * smooth;
        }

        // vanilla WalkAnimationState: speed = blocks moved per tick * 4, at most 1 (none while riding). Smoothed more
        // than vanilla's to keep the stride steady. Gliding and riptide get none either: vanilla divides the swing by
        // the flight speed, which at any real glide speed leaves the limbs still, but the eased marker's speed is too
        // unreliable to reproduce that
        const distance = Math.hypot(dx, dz);
        const still = riding || gliding || riptide;
        const target = ticks > 0 && !still ? Math.min(distance / ticks * 4, 1) : 0;
        state.speed += (target - state.speed) * smooth;
        if (state.speed < 0.01 && target === 0) state.speed = 0;
        state.walk += state.speed * ticks;

        // vanilla swimAmount eases in and out over about half a second
        state.swimAmount += ((swimPose ? 1 : 0) - state.swimAmount) * (1 - Math.exp(-dt / 0.15));
        state.glideTicks = gliding ? state.glideTicks + ticks : 0;

        const headYaw = marker.data.rotation.yaw || 0;
        const pitch = marker.data.rotation.pitch || 0;

        // the body turns towards where the player walks (or away from it when walking backwards) and otherwise
        // only follows the head once it's turned too far; flying and swimming players face where they look
        if (gliding || riptide || swimPose) {
            state.bodyYaw = headYaw;
        } else if (state.speed > 0.1 && distance > 0) {
            let moveYaw = Math.atan2(-dx, dz) * 180 / Math.PI;
            if (Math.abs(wrapDegrees(moveYaw - headYaw)) > 95) moveYaw += 180;
            state.bodyYaw += wrapDegrees(moveYaw - state.bodyYaw) * (1 - Math.exp(-dt / 0.15));
        }
        const turn = wrapDegrees(headYaw - state.bodyYaw);
        if (turn > MAX_HEAD_TURN) state.bodyYaw = headYaw - MAX_HEAD_TURN;
        if (turn < -MAX_HEAD_TURN) state.bodyYaw = headYaw + MAX_HEAD_TURN;
        state.bodyYaw = wrapDegrees(state.bodyYaw);

        // vanilla AvatarRenderer: render offset and setupRotations, in degrees about the feet. The generated models
        // face north, the game faces south at yaw 0
        const deg = Math.PI / 180;
        state.root.position.y = -MARKER_HEIGHT + (sneaking ? -2 / 16 : 0);
        state.root.rotation.y = (180 - state.bodyYaw) * deg;
        state.spin.rotation.y = 0;
        state.body.position.set(0, 0, 0);
        if (riptide) {
            state.tilt.rotation.x = (-90 - pitch) * deg;
            state.spin.rotation.y = state.age * -75 * deg;
        } else if (gliding) {
            const scale = Math.min(state.glideTicks * state.glideTicks / 100, 1);
            state.tilt.rotation.x = scale * (-90 - pitch) * deg;
        } else if (state.swimAmount > 0.001) {
            const swimTilt = pose === "swim" ? -90 - pitch : -90;
            state.tilt.rotation.x = state.swimAmount * swimTilt * deg;
            if (swimPose) state.body.position.set(0, -1, 0.3);
        } else {
            state.tilt.rotation.x = 0;
        }

        // vanilla HumanoidModel.setupAnim with its numbers. Vanilla's model space has x and y the other way round,
        // so x and y rotations are negated here, z rotations and z offsets stay
        const parts = state.parts;
        const pivot = (name, x, y, z) => parts[name] && parts[name].position.set(x / 16, y / 16, z / 16);
        const rotate = (name, x, y, z) => parts[name] && parts[name].rotation.set(-x, -y, z);
        for (const name of Object.keys(PIVOTS)) {
            if (parts[name]) pivot(name, ...PIVOTS[name]);
        }

        const swing = state.walk * 0.6662;
        const s = state.speed;
        const arm = {
            right: [Math.cos(swing + Math.PI) * 2 * s * 0.5, 0, 0],
            left: [Math.cos(swing) * 2 * s * 0.5, 0, 0],
        };
        const leg = {
            right: [Math.cos(swing) * 1.4 * s, 0.005, 0.005],
            left: [Math.cos(swing + Math.PI) * 1.4 * s, -0.005, -0.005],
        };
        let headX = gliding ? -0.7853982 : pitch * deg;
        const headY = wrapDegrees(headYaw - state.bodyYaw) * deg;
        let bodyX = 0;

        if (riding) {
            arm.right[0] += -0.62831855;
            arm.left[0] += -0.62831855;
            leg.right = [-1.4137167, 0.31415927, 0.07853982];
            leg.left = [-1.4137167, -0.31415927, -0.07853982];
        }
        // vanilla ArmPose.ITEM for a hand holding something
        for (const side of ["right", "left"]) {
            if (!info[side]) continue;
            arm[side][0] = arm[side][0] * 0.5 - 0.31415927;
            arm[side][1] = 0;
        }
        if (sneaking) {
            bodyX = 0.5;
            arm.right[0] += 0.4;
            arm.left[0] += 0.4;
            pivot("right_leg", PIVOTS.right_leg[0], PIVOTS.right_leg[1], 4);
            pivot("left_leg", PIVOTS.left_leg[0], PIVOTS.left_leg[1], 4);
            pivot("head", 0, 24 - 4.2, 0);
            pivot("body", 0, 24 - 3.2, 0);
            pivot("right_arm", PIVOTS.right_arm[0], PIVOTS.right_arm[1] - 3.2, 0);
            pivot("left_arm", PIVOTS.left_arm[0], PIVOTS.left_arm[1] - 3.2, 0);
        }

        // AnimationUtils.bobModelPart
        const bobZ = Math.cos(state.age * 0.09) * 0.05 + 0.05;
        const bobX = Math.sin(state.age * 0.067) * 0.05;
        arm.right[2] += bobZ;
        arm.right[0] += bobX;
        arm.left[2] -= bobZ;
        arm.left[0] -= bobX;

        // setupSwimAnimation: a stroke over 26 steps of the walk cycle, legs kicking
        const swim = state.swimAmount;
        if (swim > 0.001) {
            if (!gliding) headX = lerp(swim, headX, -0.7853982);
            const f = state.walk % 26;
            let target;
            if (f < 14) {
                const q = quadraticArmUpdate(f) / quadraticArmUpdate(14);
                target = {left: [0, Math.PI, Math.PI + 1.8707964 * q], right: [0, Math.PI, Math.PI - 1.8707964 * q]};
            } else if (f < 22) {
                const g = (f - 14) / 8;
                target = {
                    left: [1.5707964 * g, Math.PI, 5.012389 - 1.8707964 * g],
                    right: [1.5707964 * g, Math.PI, 1.2707963 + 1.8707964 * g],
                };
            } else {
                const g = (f - 22) / 4;
                const x = 1.5707964 - 1.5707964 * g;
                target = {left: [x, Math.PI, Math.PI], right: [x, Math.PI, Math.PI]};
            }
            for (const side of ["left", "right"]) {
                arm[side] = [
                    lerpAngle(swim, arm[side][0], target[side][0]),
                    lerpAngle(swim, arm[side][1], target[side][1]),
                    lerpAngle(swim, arm[side][2], target[side][2]),
                ];
            }
            leg.left[0] = lerp(swim, leg.left[0], 0.3 * Math.cos(state.walk * 0.33333334 + Math.PI));
            leg.right[0] = lerp(swim, leg.right[0], 0.3 * Math.cos(state.walk * 0.33333334));
        }

        rotate("head", headX, headY, 0);
        rotate("body", bodyX, 0, 0);
        rotate("right_arm", ...arm.right);
        rotate("left_arm", ...arm.left);
        rotate("right_leg", ...leg.right);
        rotate("left_leg", ...leg.left);

        // held items follow their arm. Slim arms hold them half a pixel further in (vanilla PlayerModel.translateToHand)
        for (const side of ["right", "left"]) {
            const group = state.held[side].group;
            const armPart = parts[side + "_arm"];
            if (!group || !armPart) continue;
            group.position.copy(armPart.position);
            if (state.slim) group.position.x += (side === "right" ? -0.5 : 0.5) / 16;
            group.rotation.copy(armPart.rotation);
        }

        // vanilla ElytraAnimationState: spread while gliding (less when diving), tucked when sneaking, eased 0.3 a tick
        const showWings = !!info.elytra;
        if (parts.left_wing) {
            parts.left_wing.visible = parts.right_wing.visible = showWings;
            let wx = 0.2617994, wz = -0.2617994, wy = 0;
            if (gliding) {
                const v = state.velocity;
                const length = Math.hypot(v[0], v[1], v[2]);
                let open = 1;
                if (v[1] < 0 && length > 0) open = 1 - Math.pow(-v[1] / length, 1.5);
                wx = lerp(open, 0.2617994, 0.34906584);
                wz = lerp(open, -0.2617994, -1.5707964);
            } else if (sneaking) {
                wx = 0.6981317;
                wz = -0.7853982;
                wy = 0.08726646;
            }
            const ease = 1 - Math.pow(0.7, ticks);
            state.wingX += (wx - state.wingX) * ease;
            state.wingY += (wy - state.wingY) * ease;
            state.wingZ += (wz - state.wingZ) * ease;
            const wingDrop = sneaking ? 3 : 0;
            pivot("left_wing", PIVOTS.left_wing[0], PIVOTS.left_wing[1] - wingDrop, PIVOTS.left_wing[2]);
            pivot("right_wing", PIVOTS.right_wing[0], PIVOTS.right_wing[1] - wingDrop, PIVOTS.right_wing[2]);
            rotate("left_wing", state.wingX, state.wingY, state.wingZ);
            rotate("right_wing", state.wingX, -state.wingY, -state.wingZ);
        }

        return state.speed > 0 || riptide || gliding || state.swimAmount > 0.001;
    }

    function lerp(t, a, b) {
        return a + t * (b - a);
    }

    // Mth.rotLerpRad: the short way round
    function lerpAngle(t, a, b) {
        let d = (b - a) % (2 * Math.PI);
        if (d >= Math.PI) d -= 2 * Math.PI;
        if (d < -Math.PI) d += 2 * Math.PI;
        return a + t * d;
    }

    function quadraticArmUpdate(f) {
        return -65 * f + f * f;
    }

    function wrapDegrees(angle) {
        angle %= 360;
        if (angle >= 180) angle -= 360;
        if (angle < -180) angle += 360;
        return angle;
    }

    function loadModels() {
        if (modelsLoading) return;
        const elytra = loadImage(ELYTRA_URL).then(image => elytraTexture = pixelTexture(image), () => null);
        const armor = fetchJson(ARMOR_URL).then(data => armorData = buildArmor(data), () => null);
        modelsLoading = Promise.all([fetchJson(MODEL_URLS.classic), fetchJson(MODEL_URLS.slim), elytra, armor])
            .then(([classic, slim]) => models = {classic: buildParts(classic), slim: buildParts(slim), wings: buildWings()})
            .catch(error => console.error("bluemap-entities: could not load the player models", error));
    }

    // the server's pose list, about as often as BlueMap's own live player data
    function loadPoses() {
        if (posesLoading || Date.now() - posesLoadedAt < POSES_INTERVAL_MILLIS) return;
        posesLoading = true;
        fetch(POSES_URL, {cache: "no-store"})
            .then(response => response.ok ? response.json() : {})
            .then(data => poses = data && typeof data === "object" ? data : {}, () => poses = {})
            .finally(() => {
                posesLoading = false;
                posesLoadedAt = Date.now();
            });
    }

    async function fetchJson(url, options) {
        const response = await fetch(url, options);
        if (!response.ok) throw new Error(url + ": " + response.status);
        const bytes = new Uint8Array(await response.arrayBuffer());
        // a .gz file the server didn't already unpack (gzip magic number), like the map's textures.json.gz
        if (bytes[0] === 0x1f && bytes[1] === 0x8b) {
            const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
            return new Response(stream).json();
        }
        return JSON.parse(new TextDecoder().decode(bytes));
    }

    // armor goes on with the map's own hires materials, found by texture in the map's textures.json
    function textureIndex(map, resourcePath) {
        const url = map.data.texturesUrl;
        if (!textureIndices.has(url)) {
            textureIndices.set(url, fetchJson(url).then(textures => {
                const list = Array.isArray(textures) ? textures : textures.textures;
                const indices = new Map();
                list.forEach((texture, i) => indices.set(String(texture.resourcePath).replace(/^minecraft:/, ""), i));
                return indices;
            }).catch(() => new Map()));
        }
        return textureIndices.get(url).then(indices => indices.get(resourcePath.replace(/^minecraft:/, "")));
    }

    // the armor stand armor shapes moved onto the player: each limb around its armor pivot, which then sits on the
    // player's part. The stand's leg armor is 0.1 pixel thinner than a player's (vanilla's extend(-0.1)), put back
    function buildArmor(data) {
        const geometries = {};
        for (const [slot, limbs] of Object.entries(data.parts)) {
            geometries[slot] = {};
            for (const [limb, elements] of Object.entries(limbs)) {
                const grow = limb.endsWith("_leg") ? 0.1 : 0;
                const pivot = data.pivots[limb];
                const parts = {position: [], normal: [], uv: []};
                for (const element of elements) {
                    const from = element.from.map(v => v - grow);
                    const to = element.to.map(v => v + grow);
                    for (const [direction, face] of Object.entries(element.faces))
                        addFace(parts, from, to, pivot, direction, face.uv, 16, 16);
                }
                geometries[slot][limb] = toGeometry(parts);
            }
        }
        return {...data, geometries};
    }

    /** Puts the armor the server lists on the model, when it changed. */
    function updateArmor(state, info, map) {
        const key = JSON.stringify(info.armor || null);
        if (key === state.armorKey || !armorData) return;
        state.armorKey = key;
        const load = ++state.armorLoad;

        for (const mesh of state.armorMeshes) {
            mesh.parent.remove(mesh);
            if (mesh.userData.ownGeometry) mesh.geometry.dispose();
        }
        state.armorMeshes = [];

        for (const [slot, value] of Object.entries(info.armor || {})) {
            const [item, dye] = Array.isArray(value) ? value : [value, null];
            const asset = armorData.items[item];
            const layers = asset && armorData.assets[asset] && armorData.assets[asset][ARMOR_LAYERS[slot]];
            if (!layers || !armorData.geometries[slot]) continue;
            for (const layer of layers) {
                const path = "entity/equipment/" + ARMOR_LAYERS[slot] + "/" + layer.texture;
                textureIndex(map, path).then(index => {
                    if (index === undefined || load !== state.armorLoad || !map.hiresMaterial) return;
                    const material = map.hiresMaterial[index];
                    const color = layer.dyeable ? (dye !== null && dye !== undefined ? dye : layer.undyed_color) : null;
                    for (const [limb, geometry] of Object.entries(armorData.geometries[slot])) {
                        const part = state.parts[limb];
                        if (!part) continue;
                        const mesh = new three.Mesh(color === null ? geometry : tinted(geometry, color), material);
                        mesh.userData.ownGeometry = color !== null;
                        mesh.raycast = () => {};
                        mesh.frustumCulled = false;
                        part.add(mesh);
                        state.armorMeshes.push(mesh);
                    }
                });
            }
        }
    }

    function updateHeld(viewer, state, info, map) {
        for (const side of ["right", "left"]) {
            const id = info[side] || null;
            const held = state.held[side];
            if (held.id === id) continue;
            if (held.group) {
                held.group.parent.remove(held.group);
                disposeHeld(held.group);
            }
            held.id = id;
            held.group = null;
            const load = ++held.load;
            if (!id) continue;
            heldShape(id).then(shape => shape && buildHeld(shape, side, map)).then(group => {
                if (!group) return;
                if (load !== held.load) {
                    disposeHeld(group);
                    return;
                }
                held.group = group;
                state.body.add(group);
                viewer.redraw();
            });
        }
    }

    function heldShape(id) {
        if (!heldShapes.has(id)) {
            const url = HELD_URL + id.replace(":", "/") + ".json";
            heldShapes.set(id, fetchJson(url, {cache: "no-cache"}).catch(() => {
                // not written yet or gone: try again next time it shows up
                heldShapes.delete(id);
                return null;
            }));
        }
        return heldShapes.get(id);
    }

    // a group that follows the arm (set in animate), holding the item placed in the hand like vanilla does
    function buildHeld(shape, side, map) {
        const group = new three.Object3D();
        group.rotation.order = "ZYX";
        const item = new three.Object3D();
        item.matrixAutoUpdate = false;
        item.matrix.copy(handMatrix(side === "left", shape[side]));
        group.add(item);
        return Promise.all(shape.layers.map(layer => textureIndex(map, layer.texture).then(index => {
            if (index === undefined || !map.hiresMaterial[index]) return;
            const mesh = new three.Mesh(quadGeometry(layer.quads, layer.color), map.hiresMaterial[index]);
            mesh.raycast = () => {};
            mesh.frustumCulled = false;
            item.add(mesh);
        }))).then(() => group);
    }

    function disposeHeld(group) {
        group.traverse(object => {
            if (object.isMesh) object.geometry.dispose();
        });
    }

    /**
     * Item space (blocks, 0..1) into the arm's frame: vanilla ItemInHandLayer.submitArmWithItem and
     * ItemTransform.apply ({rotation xyz in degrees, translation xyz in blocks, scale xyz}, mirrored for the left
     * hand), then x and y negated into the generated models' frame
     */
    function handMatrix(left, t) {
        const side = left ? -1 : 1;
        const deg = Math.PI / 180;
        const result = new three.Matrix4().makeScale(-1, -1, 1);
        for (const step of [
            new three.Matrix4().makeRotationX(-90 * deg),
            new three.Matrix4().makeRotationY(180 * deg),
            new three.Matrix4().makeTranslation(side / 16, 2 / 16, -10 / 16),
            new three.Matrix4().makeTranslation(side * t[3], t[4], t[5]),
            new three.Matrix4().makeRotationX(t[0] * deg),
            new three.Matrix4().makeRotationY(side * t[1] * deg),
            new three.Matrix4().makeRotationZ(side * t[2] * deg),
            new three.Matrix4().makeScale(t[6], t[7], t[8]),
            new three.Matrix4().makeTranslation(-0.5, -0.5, -0.5),
        ]) result.multiply(step);
        return result;
    }

    // the addon's quads: 4 corners then their 4 uvs, in BlueMap's corner order (triangles 0 1 2 and 0 2 3)
    function quadGeometry(quads, argb) {
        const data = {position: [], normal: [], uv: []};
        for (const q of quads) {
            const p = i => [q[i * 3], q[i * 3 + 1], q[i * 3 + 2]];
            const [a, b, c] = [p(0), p(1), p(2)];
            const u = [b[0] - a[0], b[1] - a[1], b[2] - a[2]];
            const v = [c[0] - a[0], c[1] - a[1], c[2] - a[2]];
            const n = [u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]];
            const length = Math.hypot(...n) || 1;
            for (const i of [0, 1, 2, 0, 2, 3]) {
                data.position.push(...p(i));
                data.normal.push(n[0] / length, n[1] / length, n[2] / length);
                data.uv.push(q[12 + i * 2], q[13 + i * 2]);
            }
        }
        const geometry = toGeometry(data);
        if (argb !== undefined && argb !== null) {
            const colors = geometry.getAttribute("color");
            for (let i = 0; i < colors.count; i++)
                colors.setXYZ(i, (argb >> 16 & 255) / 255, (argb >> 8 & 255) / 255, (argb & 255) / 255);
        }
        return geometry;
    }

    function tinted(geometry, rgb) {
        const copy = geometry.clone();
        const colors = copy.getAttribute("color");
        const r = (rgb >> 16 & 255) / 255, g = (rgb >> 8 & 255) / 255, b = (rgb & 255) / 255;
        for (let i = 0; i < colors.count; i++) colors.setXYZ(i, r, g, b);
        return copy;
    }

    // one geometry per part ("head" holds "head" and "head/hat"), positioned around the part's pivot in blocks
    function buildParts(model) {
        const byPart = {};
        for (const element of model.elements) {
            const name = element.name.split("/")[0];
            (byPart[name] = byPart[name] || []).push(element);
        }

        const parts = {};
        for (const [name, elements] of Object.entries(byPart)) {
            const pivot = PIVOTS[name] || [0, 0, 0];
            const data = {position: [], normal: [], uv: []};
            // block-model uvs are 0..16 across the whole texture
            for (const element of elements) {
                for (const [direction, face] of Object.entries(element.faces))
                    addFace(data, element.from, element.to, pivot, direction, face.uv, 16, 16);
            }
            parts[name] = toGeometry(data);
        }
        return parts;
    }

    function buildWings() {
        const parts = {};
        for (const [name, box] of Object.entries(WING_BOXES)) {
            const data = {position: [], normal: [], uv: []};
            const pivot = PIVOTS[name];
            const from = box.from.map((v, i) => v + pivot[i]);
            const to = box.to.map((v, i) => v + pivot[i]);
            for (let [direction, uv] of Object.entries(WING_UVS)) {
                // vanilla's mirror() swaps the two side faces' texture areas and flips every face's u
                if (box.mirror) {
                    if (direction === "east") uv = WING_UVS.west;
                    else if (direction === "west") uv = WING_UVS.east;
                    uv = [uv[2], uv[1], uv[0], uv[3]];
                }
                addFace(data, from, to, pivot, direction, uv, 64, 32);
            }
            parts[name] = toGeometry(data);
        }
        return parts;
    }

    function toGeometry(data) {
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
        return geometry;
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

    // uv in units where uWidth and vHeight span the whole texture
    function addFace(data, from, to, pivot, direction, uv, uWidth, vHeight) {
        const corners = faceCorners(from, to, direction);
        if (!corners || !uv) return;
        const u1 = uv[0] / uWidth, v1 = uv[1] / vHeight, u2 = uv[2] / uWidth, v2 = uv[3] / vHeight;
        const uvs = [[u1, v1], [u2, v1], [u2, v2], [u1, v2]];
        for (const i of [0, 3, 2, 0, 2, 1]) {
            const corner = corners[i];
            data.position.push((corner[0] - pivot[0]) / 16, (corner[1] - pivot[1]) / 16, (corner[2] - pivot[2]) / 16);
            data.normal.push(...NORMALS[direction]);
            data.uv.push(uvs[i][0], uvs[i][1]);
        }
    }

    function loadSkin(url) {
        return loadImage(url).then(prepareSkin);
    }

    function loadImage(url) {
        return new Promise((resolve, reject) => {
            const image = new Image();
            image.onload = () => resolve(image);
            image.onerror = reject;
            image.src = url;
        });
    }

    function pixelTexture(image) {
        const texture = new three.Texture(image);
        texture.magFilter = NEAREST_FILTER;
        texture.minFilter = NEAREST_FILTER;
        texture.generateMipmaps = false;
        texture.flipY = false;
        texture.needsUpdate = true;
        return texture;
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
        return {texture: pixelTexture(canvas), slim};
    }

    start();
})();
