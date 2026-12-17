// A player's skin as a 3D model that turns when dragged, drawn by the browser with CSS 3D transforms: every part is a
// box of six faces, each showing its piece of the skin. The server only sends the skin file.

import { h } from './dom.js';

const SCALE = 7;                 // CSS pixels per skin pixel
const MAX_PITCH = 60;            // degrees up or down; left and right is unlimited
const MAX_DARKENING = 0.5;       // a face seen edge-on is drawn at half brightness, never darker
const DEGREES_PER_PIXEL = 0.5;   // how far a drag turns the model
const KEY_STEP = 15;             // degrees per arrow key press
const BLEED = 0.5;               // CSS pixels each face reaches past its edges, so no seam shows between faces
const START = { yaw: 25, pitch: -10 }; // a little from the side and above, so it reads as 3D at once

// Face directions, in CSS axes (x right, y down, z toward the viewer). "right" and "left" are the player's own
// sides: their right faces the viewer's left.
const NORMALS = {
    front: [0, 0, 1], back: [0, 0, -1], right: [-1, 0, 0], left: [1, 0, 0], top: [0, -1, 0], bottom: [0, 1, 0],
};

/**
 * The model's parts. u, v: where the part's texture starts; w, h, d: its size in skin pixels; x, y, z: its centre,
 * from the middle of the model; grow: how far the outer layer stands out on each side.
 */
function parts(slim) {
    const arm = slim ? 3 : 4;
    const armX = 4 + arm / 2;
    const base = [
        { u: 0, v: 0, w: 8, h: 8, d: 8, x: 0, y: -12, z: 0 },         // head
        { u: 16, v: 16, w: 8, h: 12, d: 4, x: 0, y: -2, z: 0 },       // body
        { u: 40, v: 16, w: arm, h: 12, d: 4, x: -armX, y: -2, z: 0 }, // right arm
        { u: 32, v: 48, w: arm, h: 12, d: 4, x: armX, y: -2, z: 0 },  // left arm
        { u: 0, v: 16, w: 4, h: 12, d: 4, x: -2, y: 10, z: 0 },       // right leg
        { u: 16, v: 48, w: 4, h: 12, d: 4, x: 2, y: 10, z: 0 },       // left leg
    ];
    // The outer layers' textures: hat, jacket, sleeves and trousers.
    const outer = [[32, 0, 0.5], [16, 32, 0.25], [40, 32, 0.25], [48, 48, 0.25], [0, 32, 0.25], [0, 48, 0.25]];
    return [
        ...base.map(part => ({ ...part, grow: 0 })),
        ...base.map((part, i) => ({ ...part, u: outer[i][0], v: outer[i][1], grow: outer[i][2] })),
    ];
}

// ---- the skin texture ----

/**
 * The skin as the game uses it, as a 64×64 canvas: old 64×32 skins get their left arm and leg (the right ones
 * mirrored) and lose a hat layer that is fully opaque, and the inner layer is made opaque everywhere.
 */
async function texture(hash) {
    const image = new Image();
    image.src = `/skins/${hash}.png`;
    await image.decode();

    const canvas = document.createElement('canvas');
    canvas.width = 64;
    canvas.height = 64;
    const context = canvas.getContext('2d', { willReadFrequently: true });
    context.imageSmoothingEnabled = false;
    context.drawImage(image, 0, 0);

    if (image.height === 32) {
        // [from x, from y, width, height, to x, to y]: each face copied and mirrored, the sides swapping places.
        const copies = [
            [4, 16, 4, 4, 20, 48], [8, 16, 4, 4, 24, 48],                                  // leg top, bottom
            [0, 20, 4, 12, 24, 52], [4, 20, 4, 12, 20, 52], [8, 20, 4, 12, 16, 52], [12, 20, 4, 12, 28, 52],
            [44, 16, 4, 4, 36, 48], [48, 16, 4, 4, 40, 48],                                // arm top, bottom
            [40, 20, 4, 12, 40, 52], [44, 20, 4, 12, 36, 52], [48, 20, 4, 12, 32, 52], [52, 20, 4, 12, 44, 52],
        ];
        for (const [fromX, fromY, width, height, toX, toY] of copies) {
            context.save();
            context.translate(toX + width, toY);
            context.scale(-1, 1);
            context.drawImage(image, fromX, fromY, width, height, 0, 0, width, height);
            context.restore();
        }
        if (isOpaque(context, 32, 0, 32, 16)) context.clearRect(32, 0, 32, 16); // a solid hat area means no hat
    }
    for (const [x, y, width, height] of [[0, 0, 32, 16], [0, 16, 64, 16], [16, 48, 32, 16]]) {
        makeOpaque(context, x, y, width, height);
    }
    return canvas;
}

/**
 * One face's piece of the skin as its own image, or null if it is fully transparent (an outer layer the skin does
 * not use). Its own image, rather than a piece of the whole skin, so smoothing at its edges cannot pick up the parts
 * next to it in the skin file: those showed as thin lines around the model. It is blown up with sharp pixels, so
 * the faces can be drawn with smooth sampling: the skin's pixels stay crisp while turned edges are smoothed.
 */
function faceImage(skin, x, y, width, height) {
    const context = skin.getContext('2d', { willReadFrequently: true });
    if (context.getImageData(x, y, width, height).data.every((value, i) => i % 4 !== 3 || value === 0)) return null;

    const factor = SCALE * Math.min(3, Math.ceil(window.devicePixelRatio || 1));
    const canvas = document.createElement('canvas');
    canvas.width = width * factor;
    canvas.height = height * factor;
    const large = canvas.getContext('2d');
    large.imageSmoothingEnabled = false;
    large.drawImage(skin, x, y, width, height, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL();
}

function isOpaque(context, x, y, width, height) {
    const { data } = context.getImageData(x, y, width, height);
    for (let i = 3; i < data.length; i += 4) {
        if (data[i] < 128) return false;
    }
    return true;
}

function makeOpaque(context, x, y, width, height) {
    const pixels = context.getImageData(x, y, width, height);
    for (let i = 3; i < pixels.data.length; i += 4) pixels.data[i] = 255;
    context.putImageData(pixels, x, y);
}

// ---- the model ----

/**
 * One face: its piece of the skin (tu, tv, tw, th), stretched over width × height skin pixels plus BLEED on every
 * side; null if that piece is fully transparent. Its transparent 1px border (see profile.css) is what gets smoothed
 * at its edges.
 */
function face(name, skin, tu, tv, tw, th, width, height, transform) {
    const url = faceImage(skin, tu, tv, tw, th);
    if (!url) return null;
    const element = h('div', { className: `skin3d-face skin3d-${name}` });
    const cssWidth = width * SCALE + 2 * BLEED;
    const cssHeight = height * SCALE + 2 * BLEED;
    Object.assign(element.style, {
        width: `${cssWidth}px`,
        height: `${cssHeight}px`,
        marginLeft: `${-cssWidth / 2 - 1}px`, // centred, border included
        marginTop: `${-cssHeight / 2 - 1}px`,
        backgroundImage: `url("${url}")`,
        backgroundSize: '100% 100%',
        transform,
    });
    return element;
}

/** A box with the standard Minecraft texture layout: top and bottom above, then right, front, left and back. */
function box(part, skin) {
    const { u, v, w, h: height, d, grow } = part;
    const [sizeW, sizeH, sizeD] = [w, height, d].map(size => size + 2 * grow); // in skin pixels
    const [W, H, D] = [sizeW, sizeH, sizeD].map(size => size * SCALE);        // in CSS pixels
    const element = h('div', { className: 'skin3d-part' });
    element.style.transform = `translate3d(${part.x * SCALE}px, ${part.y * SCALE}px, ${part.z * SCALE}px)`;
    const faces = [
        face('front', skin, u + d, v + d, w, height, sizeW, sizeH, `translateZ(${D / 2}px)`),
        face('back', skin, u + 2 * d + w, v + d, w, height, sizeW, sizeH, `rotateY(180deg) translateZ(${D / 2}px)`),
        face('right', skin, u, v + d, d, height, sizeD, sizeH, `rotateY(-90deg) translateZ(${W / 2}px)`),
        face('left', skin, u + d + w, v + d, d, height, sizeD, sizeH, `rotateY(90deg) translateZ(${W / 2}px)`),
        face('top', skin, u + d, v, w, d, sizeW, sizeD, `rotateX(90deg) translateZ(${H / 2}px)`),
        face('bottom', skin, u + d + w, v, w, d, sizeW, sizeD, `rotateX(-90deg) translateZ(${H / 2}px)`),
    ].filter(Boolean);
    if (faces.length === 0) return null; // an outer layer the skin does not use
    element.append(...faces);
    return element;
}

// The last model shown, kept so the profile's refreshes do not reset how it is turned.
let shown = null;
let dragging = false;

/** While true, the profile must not be rebuilt: the model would be taken away mid-drag. */
export function isDraggingSkin() {
    return dragging;
}

/** The player's skin as a 3D model; the same element again while it is the same player and skin. */
export function skinModel(uuid, hash, slim) {
    const key = `${uuid}/${hash}/${slim}`;
    if (shown && shown.key === key) return shown.element;

    const model = h('div', { className: 'skin3d-model' });
    const element = h('div', {
        className: 'profile-skin skin3d', tabindex: '0', role: 'img',
        'aria-label': 'The player\'s skin in 3D. Drag, or use the arrow keys, to turn it.',
        title: 'Drag to turn',
    }, model);
    const view = { ...START };
    shown = { key, element };

    const update = () => {
        model.style.transform = `rotateX(${view.pitch}deg) rotateY(${view.yaw}deg)`;
        shade(model, view);
    };
    update();

    texture(hash).then(skin => {
        for (const part of parts(slim)) {
            const built = box(part, skin);
            if (built) model.append(built);
        }
    }, () => {
        element.classList.add('skin-none');
        element.title = 'The skin could not be loaded';
    });

    let last = null;
    element.addEventListener('pointerdown', event => {
        if (event.button !== 0) return;
        last = { x: event.clientX, y: event.clientY };
        dragging = true;
        element.setPointerCapture(event.pointerId);
        element.classList.add('dragging');
    });
    element.addEventListener('pointermove', event => {
        if (!last) return;
        turn(view, (event.clientX - last.x) * DEGREES_PER_PIXEL, (event.clientY - last.y) * DEGREES_PER_PIXEL);
        last = { x: event.clientX, y: event.clientY };
        update();
    });
    const stop = () => {
        last = null;
        dragging = false;
        element.classList.remove('dragging');
    };
    element.addEventListener('pointerup', stop);
    element.addEventListener('lostpointercapture', stop);
    element.addEventListener('keydown', event => {
        const step = { ArrowLeft: [-KEY_STEP, 0], ArrowRight: [KEY_STEP, 0], ArrowUp: [0, -KEY_STEP], ArrowDown: [0, KEY_STEP] }[event.key];
        if (!step) return;
        event.preventDefault();
        turn(view, step[0], step[1]);
        update();
    });
    return element;
}

/** Dragging right turns the front to the right; dragging down tips the top toward the viewer. */
function turn(view, right, down) {
    view.yaw = (view.yaw + right) % 360;
    view.pitch = Math.max(-MAX_PITCH, Math.min(MAX_PITCH, view.pitch - down));
}

/**
 * Darkens each face by how far it is turned away from the viewer: full brightness facing them, MAX_DARKENING less
 * edge-on. Every part stands straight, so faces pointing the same way share one value.
 */
function shade(model, { yaw, pitch }) {
    const a = (yaw * Math.PI) / 180;
    const b = (pitch * Math.PI) / 180;
    for (const [name, [x, y, z]] of Object.entries(NORMALS)) {
        // How much the face points at the viewer once turned: the z of rotateX(pitch) rotateY(yaw) applied to it.
        const facing = y * Math.sin(b) + (z * Math.cos(a) - x * Math.sin(a)) * Math.cos(b);
        const brightness = 1 - MAX_DARKENING * (1 - Math.max(0, facing));
        model.style.setProperty(`--shade-${name}`, brightness.toFixed(3));
    }
}
