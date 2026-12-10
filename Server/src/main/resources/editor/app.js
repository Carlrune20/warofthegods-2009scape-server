// War of the Gods editor page. Talks to rts.editor.RtsEditor (see /api/... routes there).
import * as THREE from 'three';
import { OrbitControls } from './lib/OrbitControls.js';

// ---------------------------------------------------------------------------------------------------------------
// Helpers

const $ = (id) => document.getElementById(id);
const el = (tag, attrs = {}, ...kids) => {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === 'class') e.className = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (v !== undefined && v !== null) e.setAttribute(k, v);
  }
  for (const k of kids.flat()) if (k !== null && k !== undefined) e.append(k.nodeType ? k : document.createTextNode(k));
  return e;
};

function status(text, error = false) {
  const s = $('status');
  s.textContent = text;
  s.classList.toggle('error', error);
  clearTimeout(status.t);
  if (!error) status.t = setTimeout(() => (s.textContent = ''), 4000);
}

async function api(path, opts = {}) {
  const r = await fetch('/api/' + path, {
    method: opts.method || (opts.body !== undefined ? 'POST' : 'GET'),
    body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
    headers: opts.body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
  });
  if (!r.ok) {
    const text = await r.text();
    status(text || r.statusText, true);
    throw new Error(text);
  }
  return opts.binary ? r.arrayBuffer() : r.json();
}

const debounce = (fn, ms) => {
  let t;
  return (...a) => {
    clearTimeout(t);
    t = setTimeout(() => fn(...a), ms);
  };
};

// ---------------------------------------------------------------------------------------------------------------
// Colours: the game's 16-bit HSL (6 bits hue, 3 saturation, 7 lightness), shown as the client's palette does.

const BRIGHTNESS = 0.75;

function hslToRgb(hsl) {
  const h = ((hsl >> 10) & 63) / 64 + 0.0078125;
  const s = ((hsl >> 7) & 7) / 8 + 0.0625;
  const l = (hsl & 127) / 128;
  let r = l, g = l, b = l;
  if (s !== 0) {
    const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    const p = 2 * l - q;
    const f = (t) => {
      if (t < 0) t += 1;
      if (t > 1) t -= 1;
      if (6 * t < 1) return p + (q - p) * 6 * t;
      if (2 * t < 1) return q;
      if (3 * t < 2) return p + (q - p) * (2 / 3 - t) * 6;
      return p;
    };
    r = f(h + 1 / 3); g = f(h); b = f(h - 1 / 3);
  }
  return [Math.pow(r, BRIGHTNESS), Math.pow(g, BRIGHTNESS), Math.pow(b, BRIGHTNESS)];
}

function rgbToHsl16(r, g, b) {
  r = Math.pow(r, 1 / BRIGHTNESS); g = Math.pow(g, 1 / BRIGHTNESS); b = Math.pow(b, 1 / BRIGHTNESS);
  const max = Math.max(r, g, b), min = Math.min(r, g, b);
  const l = (max + min) / 2;
  let h = 0, s = 0;
  if (max !== min) {
    const d = max - min;
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h /= 6;
  }
  const H = Math.max(0, Math.min(63, Math.floor((h - 0.0078125) * 64 + 0.5) & 63));
  const S = Math.max(0, Math.min(7, Math.round((s - 0.0625) * 8)));
  const L = Math.max(0, Math.min(127, Math.round(l * 128)));
  return (H << 10) | (S << 7) | L;
}

const toHex = (rgb) => '#' + rgb.map((c) => Math.round(Math.max(0, Math.min(1, c)) * 255).toString(16).padStart(2, '0')).join('');
const hslHex = (hsl) => toHex(hslToRgb(hsl));
function hexToHsl16(hex) {
  const n = parseInt(hex.slice(1), 16);
  return rgbToHsl16(((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255);
}

let textureColors = [];

// ---------------------------------------------------------------------------------------------------------------
// Meshes from the editor's binary format (see EditorMesh.kt).

function parseMesh(buf) {
  const dv = new DataView(buf);
  const n = dv.getUint32(0, true);
  const pos = new Float32Array(buf, 4, n * 9);
  let o = 4 + n * 36;
  const colors = new Uint16Array(buf.slice(o, o + n * 2)); o += n * 2;
  const textures = new Int16Array(buf.slice(o, o + n * 2)); o += n * 2;
  const parts = new Uint16Array(buf.slice(o, o + n * 2)); o += n * 2;
  const alpha = new Uint8Array(buf.slice(o, o + n));
  return { n, pos, colors, textures, parts, alpha };
}

const tmpColor = new THREE.Color();

function meshGeometry(m) {
  const g = new THREE.BufferGeometry();
  g.setAttribute('position', new THREE.BufferAttribute(new Float32Array(m.pos), 3));
  const col = new Float32Array(m.n * 9);
  for (let t = 0; t < m.n; t++) {
    let hsl = m.colors[t];
    const tex = m.textures[t];
    // Textured faces keep their own colour (as the standard-detail client draws most of them), except old-format
    // models, whose textured faces carry no colour (127): those show the texture's average colour.
    if (tex !== -1 && hsl === 127) hsl = textureColors[tex] > 0 ? textureColors[tex] : 0x2a50;
    const [r, g, b] = hslToRgb(hsl);
    tmpColor.setRGB(r, g, b, THREE.SRGBColorSpace);
    for (let v = 0; v < 3; v++) col.set([tmpColor.r, tmpColor.g, tmpColor.b], t * 9 + v * 3);
  }
  g.setAttribute('color', new THREE.BufferAttribute(col, 3));
  g.computeVertexNormals();
  g.computeBoundingBox();
  g.computeBoundingSphere();
  g.userData.parts = m.parts;
  return g;
}

const MATERIAL = new THREE.MeshLambertMaterial({ vertexColors: true, side: THREE.DoubleSide });
const GHOST = new THREE.MeshLambertMaterial({ vertexColors: true, side: THREE.DoubleSide, transparent: true, opacity: 0.5 });

// ---------------------------------------------------------------------------------------------------------------
// A 3D view: orbit camera, lights, ground.

class Viewer {
  constructor(host) {
    this.host = host;
    this.renderer = new THREE.WebGLRenderer({ antialias: true, preserveDrawingBuffer: true });
    this.renderer.setPixelRatio(window.devicePixelRatio);
    host.append(this.renderer.domElement);
    this.scene = new THREE.Scene();
    this.scene.background = new THREE.Color(0x6d8fb0);
    this.camera = new THREE.PerspectiveCamera(45, 1, 10, 100000);
    this.camera.position.set(600, 500, 600);
    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = true;
    this.scene.add(new THREE.HemisphereLight(0xffffff, 0x667755, 1.1));
    const sun = new THREE.DirectionalLight(0xffffff, 1.5);
    sun.position.set(-1, 2, 1.2);
    this.scene.add(sun);
    this.content = new THREE.Group();
    this.scene.add(this.content);
    this.ground = new THREE.Group();
    this.scene.add(this.ground);
    new ResizeObserver(() => this.resize()).observe(host);
    this.resize();
    const loop = () => {
      requestAnimationFrame(loop);
      if (!this.host.offsetParent) return;
      this.controls.update();
      this.renderer.render(this.scene, this.camera);
    };
    loop();
  }

  resize() {
    const w = this.host.clientWidth || 1, h = this.host.clientHeight || 1;
    this.renderer.setSize(w, h);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
  }

  clear() {
    this.content.clear();
  }

  /** A grass plane of w x h tiles with a tile grid, south-west corner at the origin (north is -z). */
  setGround(w, h, margin = 2) {
    this.ground.clear();
    const plane = new THREE.Mesh(
      new THREE.PlaneGeometry((w + margin * 2) * 128, (h + margin * 2) * 128),
      new THREE.MeshLambertMaterial({ color: 0x4f7a37 }),
    );
    plane.rotation.x = -Math.PI / 2;
    plane.position.set((w * 128) / 2, -1, -(h * 128) / 2);
    plane.name = 'ground';
    this.ground.add(plane);
    const pts = [];
    for (let x = 0; x <= w; x++) pts.push(x * 128, 0, 0, x * 128, 0, -h * 128);
    for (let y = 0; y <= h; y++) pts.push(0, 0, -y * 128, w * 128, 0, -y * 128);
    const g = new THREE.BufferGeometry();
    g.setAttribute('position', new THREE.Float32BufferAttribute(pts, 3));
    this.ground.add(new THREE.LineSegments(g, new THREE.LineBasicMaterial({ color: 0x2f4a20 })));
  }

  frame(box) {
    const c = box.getCenter(new THREE.Vector3());
    const size = box.getSize(new THREE.Vector3()).length() || 300;
    this.controls.target.copy(c);
    const dir = new THREE.Vector3(0.8, 0.75, 1).normalize();
    this.camera.position.copy(c).addScaledVector(dir, size * 1.1);
    this.camera.near = size / 200;
    this.camera.far = size * 50;
    this.camera.updateProjectionMatrix();
  }

  ray(event) {
    const r = this.renderer.domElement.getBoundingClientRect();
    const v = new THREE.Vector2(((event.clientX - r.left) / r.width) * 2 - 1, -((event.clientY - r.top) / r.height) * 2 + 1);
    const ray = new THREE.Raycaster();
    ray.setFromCamera(v, this.camera);
    return ray;
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Tabs

for (const b of document.querySelectorAll('button.tab')) {
  b.addEventListener('click', () => {
    document.querySelectorAll('button.tab').forEach((x) => x.classList.toggle('active', x === b));
    document.querySelectorAll('.page').forEach((p) => p.classList.toggle('active', p.id === b.dataset.tab));
    if (b.dataset.tab === 'buildings') Buildings.init();
  });
}

// ---------------------------------------------------------------------------------------------------------------
// Units and NPCs

const Npcs = {
  viewer: null,
  id: null,
  cache: null, // the NPC as the cache has it
  edit: null, // the NPC as edited (same shape as cache)
  palette: { colors: [], textures: [] },
  units: [],

  async init() {
    this.viewer = new Viewer($('npc-view'));
    this.viewer.setGround(3, 3, 1);
    this.viewer.ground.position.set(-192, 0, 192);
    $('npc-search').addEventListener('input', debounce(() => this.search(), 200));
    $('units-save').addEventListener('click', () => this.saveUnits());
    await this.loadUnits();
    this.search();
  },

  async loadUnits() {
    this.units = await api('units');
    const t = $('units');
    t.replaceChildren(el('tr', {}, el('th', {}, 'Unit'), el('th', {}, 'Saradomin'), el('th', {}, 'Zamorak')));
    for (const u of this.units) {
      const cells = ['SARADOMIN', 'ZAMORAK'].map((g) => {
        const e = u.gods[g];
        const input = el('input', { type: 'number', value: e.npc, title: `Built in: ${e.builtIn}` });
        input.addEventListener('input', () => {
          e.npc = parseInt(input.value) || 0;
          $('units-save').disabled = false;
        });
        return el('td', {}, input, ' ', el('a', { onclick: () => this.open(e.npc), title: 'Edit this NPC' }, e.name));
      });
      t.append(el('tr', {}, el('td', {}, u.name), ...cells));
    }
    $('units-save').disabled = true;
  },

  async saveUnits() {
    const body = {};
    for (const u of this.units) body[u.kind] = { SARADOMIN: u.gods.SARADOMIN.npc, ZAMORAK: u.gods.ZAMORAK.npc };
    this.units = await api('units', { method: 'PUT', body });
    await this.loadUnits();
    status('Unit choices saved');
  },

  async search() {
    const res = await api('npcs?q=' + encodeURIComponent($('npc-search').value));
    const ul = $('npc-results');
    ul.replaceChildren(
      ...res.map((n) =>
        el('li', { class: n.id === this.id ? 'active' : '', onclick: () => this.open(n.id) },
          el('span', {}, n.name, n.edited ? el('span', { class: 'tag' }, ' edited') : null),
          el('span', { class: 'id' }, (n.combat > 0 ? `lvl ${n.combat}  ` : '') + '#' + n.id)),
      ),
    );
    if (!res.length) ul.append(el('li', {}, $('npc-search').value ? 'Nothing found' : 'No edited NPCs yet: search for one'));
  },

  async open(id) {
    const r = await api('npc?id=' + id);
    this.id = id;
    this.cache = r.cache;
    this.edit = structuredClone(r.effective);
    this.usedBy = r.usedBy;
    this.hasOverride = !!r.override;
    await this.loadPalette();
    this.form();
    this.preview(true);
    document.querySelectorAll('#npc-results li').forEach((li) => li.classList.toggle('active', li.textContent.endsWith('#' + id)));
  },

  async loadPalette() {
    this.palette = await api('model/palette?ids=' + this.edit.models.join(','));
  },

  /** The override: only what differs from the cache. */
  override() {
    const o = {};
    const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
    for (const k of ['name', 'models', 'headModels', 'size', 'recolors', 'retextures', 'combatLevel', 'resizeX', 'resizeY', 'renderAnim', 'ambient', 'contrast']) {
      if (!same(this.edit[k], this.cache[k])) o[k] = this.edit[k];
    }
    return o;
  },

  preview: debounce(async function (frame = false) {
    const e = Npcs.edit;
    const buf = await api('npc/mesh', { body: { models: e.models, recolors: e.recolors, retextures: e.retextures, resizeX: e.resizeX, resizeY: e.resizeY }, binary: true });
    const g = meshGeometry(parseMesh(buf));
    const v = Npcs.viewer;
    v.clear();
    v.content.add(new THREE.Mesh(g, MATERIAL));
    v.setGround(e.size, e.size, 1);
    v.ground.position.set((-e.size * 128) / 2, 0, (e.size * 128) / 2);
    if (frame) v.frame(g.boundingBox.isEmpty() ? new THREE.Box3(new THREE.Vector3(-100, 0, -100), new THREE.Vector3(100, 200, 100)) : g.boundingBox);
  }, 120),

  changed(rebuildForm = false) {
    this.preview();
    if (rebuildForm) this.form();
    const dirty = JSON.stringify(this.override()) !== JSON.stringify(this.savedOverride ?? null);
    $('npc-save') && ($('npc-save').textContent = 'Save NPC' + (dirty ? ' *' : ''));
  },

  form() {
    const e = this.edit, c = this.cache;
    const f = $('npc-form');
    f.replaceChildren();
    const num = (key, label, hint) => {
      const i = el('input', { type: 'number', value: e[key], class: 'num5' });
      i.addEventListener('input', () => {
        e[key] = parseInt(i.value);
        if (Number.isNaN(e[key])) e[key] = c[key];
        this.changed();
      });
      return el('div', { class: 'field' }, el('label', { title: hint || '' }, label), el('div', {}, i, e[key] !== c[key] ? el('span', { class: 'hint' }, ` cache: ${c[key]}`) : null));
    };
    const name = el('input', { value: e.name });
    name.addEventListener('input', () => {
      e.name = name.value;
      this.changed();
    });
    f.append(
      el('section', {},
        el('h2', {}, `NPC #${this.id}`, this.hasOverride ? el('span', { class: 'badge edited' }, ' edited') : null),
        this.usedBy.length ? el('p', { class: 'hint' }, 'Used by: ' + this.usedBy.join(', ')) : null,
        e.multi ? el('p', { class: 'hint' }, 'This NPC changes into other NPCs by game state; the preview shows its own models.') : null,
        el('div', { class: 'field' }, el('label', {}, 'Name'), name),
        num('combatLevel', 'Combat level'),
        num('size', 'Size (tiles)', 'How many tiles wide the NPC is'),
        num('resizeX', 'Width scale', '128 is normal size (both horizontal axes)'),
        num('resizeY', 'Height scale', '128 is normal size'),
        num('renderAnim', 'Stand/walk set', 'Render animation (BAS) id: the stand, walk and run animations'),
        num('ambient', 'Ambient light'),
        num('contrast', 'Contrast'),
      ),
    );

    // Models
    const models = el('div', { class: 'chips' },
      ...e.models.map((m, i) =>
        el('span', { class: 'chip', title: 'Model ' + m }, String(m),
          el('button', { title: 'Remove this model', onclick: async () => {
            e.models.splice(i, 1);
            await this.loadPalette();
            this.changed(true);
          } }, '×'))),
    );
    const add = el('input', { type: 'number', placeholder: 'model id', class: 'num5' });
    f.append(el('section', {}, el('h2', {}, 'Model parts'),
      el('p', { class: 'hint' }, 'Body parts are separate models (head, body, legs, weapon...). Add or remove ids to swap parts.'),
      models,
      el('div', { class: 'row' }, add, el('button', { onclick: async () => {
        const v = parseInt(add.value);
        if (Number.isNaN(v)) return;
        e.models.push(v);
        await this.loadPalette();
        this.changed(true);
      } }, 'Add part'))));

    // Recolours
    const recolorOf = (from) => {
      const p = e.recolors.find((r) => r[0] === from);
      return p ? p[1] : from;
    };
    const setRecolor = (from, to) => {
      e.recolors = e.recolors.filter((r) => r[0] !== from);
      if (to !== from) e.recolors.push([from, to]);
      this.changed();
    };
    const table = el('table', { class: 'colors' }, el('tr', {}, el('th', {}, 'Model colour'), el('th', {}, ''), el('th', {}, 'Shown as'), el('th', {}, 'HSL')));
    for (const [color, count] of this.palette.colors) {
      const now = recolorOf(color);
      const picker = el('input', { type: 'color', value: hslHex(now) });
      const field = el('input', { type: 'number', value: now, class: 'num5', min: 0, max: 65535 });
      const label = el('span', { class: now !== color ? 'changed' : '' }, now !== color ? 'changed' : '');
      picker.addEventListener('input', () => {
        const v = hexToHsl16(picker.value);
        field.value = v;
        label.textContent = v !== color ? 'changed' : '';
        setRecolor(color, v);
      });
      field.addEventListener('input', () => {
        const v = parseInt(field.value);
        if (Number.isNaN(v)) return;
        picker.value = hslHex(v);
        setRecolor(color, v & 0xffff);
      });
      table.append(el('tr', { title: `${count} faces` },
        el('td', {}, el('span', { class: 'swatch', style: `background:${hslHex(color)}` }), ' ', el('span', { class: 'mono' }, String(color))),
        el('td', {}, '→'),
        el('td', {}, picker, ' ', label),
        el('td', {}, field),
        el('td', {}, el('button', { title: 'Back to the model colour', onclick: () => {
          setRecolor(color, color);
          this.form();
        } }, '↺'))));
    }
    const extra = e.recolors.filter((r) => !this.palette.colors.some((p) => p[0] === r[0]));
    f.append(el('section', {}, el('h2', {}, 'Colours'),
      el('p', { class: 'hint' }, 'Every colour of the model parts. Pick a new colour to recolour all faces of that colour.'),
      table,
      extra.length ? el('p', { class: 'hint' }, `${extra.length} recolour(s) for colours the current parts don't use are kept.`) : null));

    // Retextures
    if (this.palette.textures.length) {
      const tt = el('table', {}, el('tr', {}, el('th', {}, 'Texture'), el('th', {}, 'Shown as')));
      for (const [tex] of this.palette.textures) {
        const p = e.retextures.find((r) => r[0] === tex);
        const i = el('input', { type: 'number', value: p ? p[1] : tex, class: 'num' });
        i.addEventListener('input', () => {
          const v = parseInt(i.value);
          e.retextures = e.retextures.filter((r) => r[0] !== tex);
          if (!Number.isNaN(v) && v !== tex) e.retextures.push([tex, v]);
          this.changed();
        });
        tt.append(el('tr', {}, el('td', {}, el('span', { class: 'swatch', style: `background:${hslHex(textureColors[tex] > 0 ? textureColors[tex] : 0)}` }), ' ' + tex), el('td', {}, i)));
      }
      f.append(el('section', {}, el('h2', {}, 'Textures'), tt));
    }

    // Save
    this.savedOverride = this.hasOverride ? this.override() : null;
    f.append(el('section', {}, el('h2', {}, 'Save'),
      el('div', { class: 'row' },
        el('button', { id: 'npc-save', class: 'primary', onclick: () => this.save() }, 'Save NPC'),
        el('button', { onclick: () => this.revert() }, 'Back to cache'),
        el('button', { onclick: () => this.open(this.id) }, 'Discard changes')),
      el('p', { class: 'hint' }, 'Saved changes reach the game when the server starts (or /rts content reload) and clients log in again.')));
  },

  async save() {
    const r = await api('npc?id=' + this.id, { method: 'PUT', body: this.override() });
    this.hasOverride = !!r.override;
    this.form();
    this.search();
    this.loadUnits();
    status(`NPC ${this.id} saved`);
  },

  async revert() {
    await api('npc?id=' + this.id, { method: 'DELETE' });
    await this.open(this.id);
    this.search();
    this.loadUnits();
    status(`NPC ${this.id} is back to the cache's look`);
  },
};

// ---------------------------------------------------------------------------------------------------------------
// Buildings

const SHAPE_TYPES = {
  0: [0], 1: [1], 2: [2], 3: [3], 4: [4, 5, 6, 7, 8], 9: [9], 10: [10, 11], 22: [22],
  12: [12], 13: [13], 14: [14], 15: [15], 16: [16], 17: [17], 18: [18], 19: [19], 20: [20], 21: [21],
};
const TYPE_NAMES = {
  0: 'wall (straight)', 1: 'wall (diagonal corner)', 2: 'wall (corner)', 3: 'wall (square corner)',
  4: 'wall decoration', 5: 'wall decoration (offset)', 6: 'diagonal decoration', 7: 'diagonal decoration (inside)', 8: 'diagonal decoration (both)',
  9: 'diagonal wall', 10: 'scenery', 11: 'scenery (diagonal)',
  12: 'roof (straight)', 13: 'roof (diagonal edge)', 14: 'roof (diagonal)', 15: 'roof (inner corner)', 16: 'roof (outer corner)', 17: 'roof (flat)',
  18: 'roof edge (straight)', 19: 'roof edge (diagonal)', 20: 'roof edge (corner)', 21: 'roof edge (flat)', 22: 'ground decoration',
};
const ROT_NAMES = ['0 (west / south-west)', '1 (north / north-west)', '2 (east / north-east)', '3 (south / south-east)'];

const locInfos = new Map();
const locInfo = (id) => {
  if (!locInfos.has(id)) locInfos.set(id, api('loc?id=' + id));
  return locInfos.get(id);
};
const geometries = new Map();
const locName = (info) => (!info ? '?' : info.name && info.name !== 'null' ? info.name : '(unnamed)');

const Buildings = {
  started: false,
  viewer: null,
  meta: null,
  look: null, // {width, height, parts: [[id, dx, dy, z, type, rot, role], ...]}
  shown: null, // what is drawn (the look, or a variant of it)
  selected: -1,
  placing: null,
  undo: [],
  redo: [],
  dirty: false,

  async init() {
    if (this.started) return;
    this.started = true;
    this.viewer = new Viewer($('b-view'));
    this.meta = await api('buildings');
    const kinds = $('b-kind');
    for (const k of this.meta.kinds) kinds.append(el('option', { value: k.name }, k.name.replace(/_/g, ' ').toLowerCase()));
    for (const g of this.meta.gods) $('b-god').append(el('option', { value: g }, g[0] + g.slice(1).toLowerCase()));
    for (let a = 1; a <= this.meta.ages; a++) $('b-age').append(el('option', { value: a }, 'Age ' + ['I', 'II', 'III', 'IV'][a - 1]));
    for (const r of this.meta.roles) $('b-role-filter').append(el('option', { value: r }, r.toLowerCase()));
    for (const id of ['b-kind', 'b-god', 'b-age']) $(id).addEventListener('change', () => this.load());
    $('b-state').addEventListener('change', () => this.draw());
    $('b-variant').addEventListener('input', () => this.draw());
    $('b-role-filter').addEventListener('change', () => this.list());
    $('b-save').addEventListener('click', () => this.save());
    $('b-revert').addEventListener('click', () => this.revert());
    $('b-undo').addEventListener('click', () => this.doUndo());
    $('b-redo').addEventListener('click', () => this.doRedo());
    $('b-clear').addEventListener('click', () => {
      this.change(() => (this.look.parts = []));
    });
    $('b-footprint').addEventListener('click', () => this.setFootprint());
    $('t-add').addEventListener('click', () => this.addTemplate());
    $('loc-search').addEventListener('input', debounce(() => this.searchLocs(), 250));
    const canvas = this.viewer.renderer.domElement;
    let down = null;
    canvas.addEventListener('pointerdown', (e) => (down = [e.clientX, e.clientY]));
    canvas.addEventListener('pointerup', (e) => {
      if (!down || Math.hypot(e.clientX - down[0], e.clientY - down[1]) > 4 || e.button !== 0) return;
      this.click(e);
    });
    canvas.addEventListener('pointermove', (e) => this.hover(e));
    window.addEventListener('keydown', (e) => this.key(e));
    window.addEventListener('beforeunload', (e) => {
      if (this.dirty) e.preventDefault();
    });
    await this.load();
  },

  key() {
    return `${$('b-kind').value}/${$('b-god').value}/${$('b-age').value}`;
  },

  async load() {
    if (this.dirty && !confirm('Leave this look without saving?')) return;
    const q = `kind=${$('b-kind').value}&god=${$('b-god').value}&age=${$('b-age').value}`;
    const r = await api('look?' + q);
    this.look = { width: r.width, height: r.height, parts: r.parts };
    this.edited = r.edited;
    this.undo = [];
    this.redo = [];
    this.selected = -1;
    this.setDirty(false);
    const kind = this.meta.kinds.find((k) => k.name === $('b-kind').value);
    $('b-w').value = kind.footprint[0];
    $('b-h').value = kind.footprint[1];
    await this.draw(true);
  },

  setDirty(d) {
    this.dirty = d;
    const b = $('b-edited');
    b.textContent = (this.edited ? 'Edited look' : 'Built-in look') + (d ? ' (unsaved changes)' : '');
    b.classList.toggle('edited', this.edited || d);
    $('b-save').textContent = 'Save look' + (d ? ' *' : '');
  },

  /** Runs an edit with undo. */
  change(fn) {
    this.undo.push(JSON.stringify(this.look));
    this.redo = [];
    fn();
    this.setDirty(true);
    this.draw();
  },

  doUndo() {
    if (!this.undo.length) return;
    this.redo.push(JSON.stringify(this.look));
    this.look = JSON.parse(this.undo.pop());
    this.setDirty(true);
    this.draw();
  },

  doRedo() {
    if (!this.redo.length) return;
    this.undo.push(JSON.stringify(this.look));
    this.look = JSON.parse(this.redo.pop());
    this.setDirty(true);
    this.draw();
  },

  editable() {
    return $('b-state').value === 'finished';
  },

  async geometry(id, type, rot, wo) {
    const k = `${id}/${type}/${rot}/${wo}`;
    if (!geometries.has(k)) {
      geometries.set(k, api(`loc/mesh?id=${id}&type=${type}&rot=${rot}&wo=${wo}`, { binary: true }).then((b) => meshGeometry(parseMesh(b))));
    }
    return geometries.get(k);
  },

  async draw(frame = false) {
    const token = (this.drawToken = (this.drawToken || 0) + 1);
    let shown = this.look;
    if (!this.editable()) {
      shown = await api(`look/variant?state=${$('b-state').value}&variant=${$('b-variant').value || 0}`, { body: this.look });
    }
    // Wall offsets for wall decorations: the walloff of the wall on the same tile and floor.
    const ids = [...new Set(shown.parts.map((p) => p[0]))];
    const infos = new Map(await Promise.all(ids.map(async (id) => [id, await locInfo(id)])));
    const walls = new Map();
    for (const p of shown.parts) if (p[4] <= 3) walls.set(`${p[1]},${p[2]},${p[3]}`, infos.get(p[0])?.walloff ?? 16);
    const meshes = await Promise.all(shown.parts.map(async (p, i) => {
      const [id, dx, dy, z, type, rot] = p;
      const wo = type >= 5 && type <= 8 ? walls.get(`${dx},${dy},${z}`) ?? 16 : 16;
      const g = await this.geometry(id, type, rot, wo);
      const m = new THREE.Mesh(g, MATERIAL);
      m.position.set(dx * 128, z * 240, -dy * 128);
      m.userData.index = i;
      return m;
    }));
    if (token !== this.drawToken) return;
    this.shown = shown;
    const v = this.viewer;
    v.clear();
    for (const m of meshes) v.content.add(m);
    v.setGround(shown.width, shown.height);
    if (this.selected >= shown.parts.length || !this.editable()) this.selected = -1;
    this.highlight();
    if (frame) {
      const box = new THREE.Box3(new THREE.Vector3(0, 0, -shown.height * 128), new THREE.Vector3(shown.width * 128, 400, 0));
      v.frame(box);
    }
    $('b-help').style.display = this.editable() ? '' : 'none';
    this.list();
    this.inspector();
  },

  highlight() {
    const v = this.viewer;
    v.scene.getObjectByName('selection')?.removeFromParent();
    v.scene.getObjectByName('placing')?.removeFromParent();
    if (this.selected < 0) return;
    const m = v.content.children.find((c) => c.userData.index === this.selected);
    const p = this.look.parts[this.selected];
    let box;
    if (m && !m.geometry.boundingBox.isEmpty()) {
      box = m.geometry.boundingBox.clone().translate(m.position);
    } else {
      box = new THREE.Box3(new THREE.Vector3(p[1] * 128, p[3] * 240, -(p[2] + 1) * 128), new THREE.Vector3((p[1] + 1) * 128, p[3] * 240 + 60, -p[2] * 128));
    }
    const helper = new THREE.Box3Helper(box, 0xffd400);
    helper.name = 'selection';
    v.scene.add(helper);
  },

  partAt(event) {
    const hits = this.viewer.ray(event).intersectObjects(this.viewer.content.children, false);
    return hits.length ? hits[0].object.userData.index : -1;
  },

  tileAt(event, plane = 0) {
    const ray = this.viewer.ray(event).ray;
    const p = new THREE.Vector3();
    if (!ray.intersectPlane(new THREE.Plane(new THREE.Vector3(0, 1, 0), -plane * 240), p)) return null;
    return [Math.floor(p.x / 128), Math.floor(-p.z / 128)];
  },

  click(e) {
    if (!this.editable()) return;
    if (this.placing) {
      const t = this.tileAt(e, this.placing.z);
      if (!t) return;
      const [x, y] = t;
      if (x < 0 || y < 0 || x >= this.look.width || y >= this.look.height) return status('Place it inside the footprint', true);
      const pl = this.placing;
      this.change(() => {
        this.look.parts.push([pl.id, x, y, pl.z, pl.type, pl.rot, pl.role]);
        this.selected = this.look.parts.length - 1;
      });
      if (!e.shiftKey) this.stopPlacing();
      return;
    }
    this.select(this.partAt(e));
  },

  hover(e) {
    if (!this.placing) return;
    const t = this.tileAt(e, this.placing.z);
    const v = this.viewer;
    v.scene.getObjectByName('placing')?.removeFromParent();
    if (!t) return;
    const pl = this.placing;
    this.geometry(pl.id, pl.type, pl.rot, 16).then((g) => {
      if (this.placing !== pl) return;
      v.scene.getObjectByName('placing')?.removeFromParent();
      const m = new THREE.Mesh(g, GHOST);
      m.name = 'placing';
      m.position.set(t[0] * 128, pl.z * 240, -t[1] * 128);
      v.scene.add(m);
    });
  },

  select(i) {
    this.selected = i;
    this.highlight();
    this.inspector();
    document.querySelectorAll('#b-parts li').forEach((li) => li.classList.toggle('active', +li.dataset.i === i));
    const li = document.querySelector(`#b-parts li[data-i="${i}"]`);
    li?.scrollIntoView({ block: 'nearest' });
  },

  key(e) {
    if (!$('buildings').classList.contains('active')) return;
    if (e.target.matches('input, select, textarea')) return;
    if ((e.ctrlKey || e.metaKey) && e.key === 'z') {
      e.preventDefault();
      return e.shiftKey ? this.doRedo() : this.doUndo();
    }
    if ((e.ctrlKey || e.metaKey) && e.key === 'y') {
      e.preventDefault();
      return this.doRedo();
    }
    if (e.key === 'Escape') {
      this.stopPlacing();
      return this.select(-1);
    }
    if (this.placing && (e.key === 'r' || e.key === 'R')) {
      this.placing.rot = (this.placing.rot + 1) & 3;
      return;
    }
    if (!this.editable() || this.selected < 0) return;
    const p = this.look.parts[this.selected];
    const move = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, 1], ArrowDown: [0, -1] }[e.key];
    if (move) {
      e.preventDefault();
      // Arrows move on the map as seen from the camera's side: up is north when looking north.
      const dir = new THREE.Vector3();
      this.viewer.camera.getWorldDirection(dir);
      const ang = Math.round(Math.atan2(dir.x, -dir.z) / (Math.PI / 2)) & 3; // 0 north, 1 east, 2 south, 3 west
      let [mx, my] = move;
      for (let k = 0; k < ang; k++) [mx, my] = [my, -mx];
      return this.change(() => {
        p[1] = Math.max(0, Math.min(this.look.width - 1, p[1] + mx));
        p[2] = Math.max(0, Math.min(this.look.height - 1, p[2] + my));
      });
    }
    if (e.key === 'r' || e.key === 'R') return this.change(() => (p[5] = (p[5] + (e.shiftKey ? 3 : 1)) & 3));
    if (e.key === 'PageUp') return this.change(() => (p[3] = Math.min(3, p[3] + 1)));
    if (e.key === 'PageDown') return this.change(() => (p[3] = Math.max(0, p[3] - 1)));
    if (e.key === 'Delete' || e.key === 'Backspace') {
      e.preventDefault();
      return this.remove(this.selected);
    }
    if (e.key === 'd' || e.key === 'D') return this.duplicate(this.selected);
  },

  remove(i) {
    this.change(() => {
      this.look.parts.splice(i, 1);
      this.selected = -1;
    });
  },

  duplicate(i) {
    const p = this.look.parts[i].slice();
    p[1] = Math.min(this.look.width - 1, p[1] + 1);
    this.change(() => {
      this.look.parts.push(p);
      this.selected = this.look.parts.length - 1;
    });
  },

  async list() {
    const ul = $('b-parts');
    const parts = this.editable() ? this.look.parts : this.shown?.parts || [];
    const filter = $('b-role-filter').value;
    $('b-count').textContent = `(${parts.length})`;
    const ids = [...new Set(parts.map((p) => p[0]))];
    const infos = new Map(await Promise.all(ids.map(async (id) => [id, await locInfo(id)])));
    ul.replaceChildren(
      ...parts.map((p, i) => [p, i]).filter(([p]) => !filter || p[6] === filter).slice(0, 1500).map(([p, i]) =>
        el('li', { 'data-i': i, class: i === this.selected ? 'active' : '', onclick: () => this.editable() && this.select(i) },
          el('span', {}, locName(infos.get(p[0])), el('span', { class: 'tag' }, ' ' + p[6].toLowerCase())),
          el('span', { class: 'id' }, `${p[1]},${p[2]}${p[3] ? ' f' + p[3] : ''}  #${p[0]}`))),
    );
  },

  async inspector() {
    const sec = $('b-selected');
    sec.replaceChildren(el('h2', {}, 'Selected piece'));
    if (!this.editable()) {
      sec.append(el('p', { class: 'hint' }, 'Switch the preview back to Finished to edit.'));
      return;
    }
    if (this.selected < 0) {
      sec.append(el('p', { class: 'hint' }, 'Nothing selected. Click a piece in the view or the list.'));
      return;
    }
    const i = this.selected;
    const p = this.look.parts[i];
    const info = await locInfo(p[0]);
    if (this.selected !== i) return;
    const field = (label, input) => el('div', { class: 'field' }, el('label', {}, label), input);
    const numIn = (idx, min, max) => {
      const n = el('input', { type: 'number', value: p[idx], min, max, class: 'num5' });
      n.addEventListener('change', () => {
        const v = parseInt(n.value);
        if (Number.isNaN(v)) return;
        this.change(() => (p[idx] = Math.max(min, Math.min(max, v))));
      });
      return n;
    };
    const types = el('select', {});
    const allowed = new Set(info.shapes.flatMap((s) => SHAPE_TYPES[s] || []));
    for (let t = 0; t <= 22; t++) if (allowed.has(t) || t === p[4]) types.append(el('option', { value: t, selected: t === p[4] ? '' : null }, `${t}: ${TYPE_NAMES[t]}`));
    types.addEventListener('change', () => this.change(() => (p[4] = parseInt(types.value))));
    const rot = el('select', {}, ...ROT_NAMES.map((n, r) => el('option', { value: r, selected: r === p[5] ? '' : null }, n)));
    rot.addEventListener('change', () => this.change(() => (p[5] = parseInt(rot.value))));
    const role = el('select', {}, ...this.meta.roles.map((r) => el('option', { value: r, selected: r === p[6] ? '' : null }, r.toLowerCase())));
    role.addEventListener('change', () => this.change(() => (p[6] = role.value)));
    const idIn = el('input', { type: 'number', value: p[0], class: 'num5' });
    idIn.addEventListener('change', () => {
      const v = parseInt(idIn.value);
      if (!Number.isNaN(v)) this.change(() => (p[0] = v));
    });
    sec.append(
      el('p', {}, el('b', {}, locName(info)), el('span', { class: 'hint' }, `  ${info.width}x${info.length} tiles`)),
      field('Scenery id', idIn),
      field('Object type', types),
      field('Rotation', rot),
      field('Tile x (east)', numIn(1, 0, this.look.width - 1)),
      field('Tile y (north)', numIn(2, 0, this.look.height - 1)),
      field('Floor', numIn(3, 0, 3)),
      field('Role', role),
      el('p', { class: 'hint' }, 'Role: wall goes up first and falls last; inside, upper and roof follow; yard is the fenced area; scaffold, rubble and fire only show on sites and damaged buildings.'),
      el('div', { class: 'row' },
        el('button', { onclick: () => this.duplicate(i) }, 'Duplicate'),
        el('button', { class: 'danger', onclick: () => this.remove(i) }, 'Delete')),
    );
  },

  async searchLocs() {
    const q = $('loc-search').value.trim();
    const ul = $('loc-results');
    if (!q) return ul.replaceChildren();
    const res = await api('locs?q=' + encodeURIComponent(q));
    for (const r of res) locInfos.set(r.id, Promise.resolve(r));
    ul.replaceChildren(...res.map((r) =>
      el('li', { onclick: () => this.startPlacing(r), title: 'Object types: ' + r.shapes.join(', ') },
        el('span', {}, locName(r)), el('span', { class: 'id' }, `${r.width}x${r.length}  #${r.id}`))));
    if (!res.length) ul.append(el('li', {}, 'Nothing found'));
  },

  startPlacing(info) {
    if (!this.editable()) {
      $('b-state').value = 'finished';
      this.draw();
    }
    const shape = info.shapes.includes(10) ? 10 : info.shapes[0];
    const type = (SHAPE_TYPES[shape] || [10])[0];
    const role = type <= 3 || type === 9 ? 'WALL' : type >= 12 && type <= 21 ? 'ROOF' : 'YARD';
    const z = this.selected >= 0 ? this.look.parts[this.selected][3] : 0;
    this.placing = { id: info.id, type, rot: 0, z, role };
    status(`Placing ${locName(info)}: click a tile (Shift-click to place several, R turns, Esc stops)`);
  },

  stopPlacing() {
    this.placing = null;
    this.viewer.scene.getObjectByName('placing')?.removeFromParent();
  },

  async addTemplate() {
    const v = ['t-x', 't-y', 't-w', 't-h', 't-dx', 't-dy'].map((id) => parseInt($(id).value));
    if (v.slice(0, 4).some(Number.isNaN)) return status('Fill in x, y, w and h', true);
    const t = await api(`template?x=${v[0]}&y=${v[1]}&w=${v[2]}&h=${v[3]}`);
    const ox = v[4] || 0, oy = v[5] || 0;
    const parts = t.parts.map((p) => [p[0], p[1] + ox, p[2] + oy, p[3], p[4], p[5], p[6]])
      .filter((p) => p[1] >= 0 && p[2] >= 0 && p[1] < this.look.width && p[2] < this.look.height);
    this.change(() => this.look.parts.push(...parts));
    status(`Added ${parts.length} pieces` + (parts.length < t.parts.length ? ` (${t.parts.length - parts.length} fell outside the footprint)` : ''));
  },

  async setFootprint() {
    const w = parseInt($('b-w').value), h = parseInt($('b-h').value);
    if (!(w > 0 && h > 0)) return;
    this.meta = await api(`footprint?kind=${$('b-kind').value}&w=${w}&h=${h}`);
    this.change(() => {
      this.look.width = w;
      this.look.height = h;
      this.look.parts = this.look.parts.filter((p) => p[1] < w && p[2] < h);
    });
    status('Footprint set for every look of this kind');
  },

  async save() {
    const q = `kind=${$('b-kind').value}&god=${$('b-god').value}&age=${$('b-age').value}`;
    const r = await api('look?' + q, { method: 'PUT', body: this.look });
    this.edited = r.edited;
    this.setDirty(false);
    status('Look saved');
  },

  async revert() {
    if (!confirm('Throw away the edited look and go back to the built-in design?')) return;
    const q = `kind=${$('b-kind').value}&god=${$('b-god').value}&age=${$('b-age').value}`;
    await api('look?' + q, { method: 'DELETE' });
    this.dirty = false;
    await this.load();
    status('Back to the built-in look');
  },
};

// ---------------------------------------------------------------------------------------------------------------

(async () => {
  textureColors = await api('textures');
  await Npcs.init();
  if (location.hash === '#buildings') document.querySelector('button.tab[data-tab=buildings]').click();
  window.editor = { Npcs, Buildings };
})();
