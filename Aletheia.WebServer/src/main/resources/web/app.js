// Aletheia web client: the context tree, drawn like the desktop GUI's
// ContextJTree. Rows come pre-rendered from the server (/api/v1/tree) as
// styled spans; this script only builds and drives the tree.
"use strict";

const API = "api/v1/tree";
const PAGE = 200;

const treeEl = document.getElementById("tree");
const rootsEl = document.getElementById("roots");

// While requests take a while (loading a group of rows, revealing a
// statement…), the mouse pointer shows the wait cursor. Short ones don't, to
// avoid flicker.
const BUSY_DELAY_MS = 150;
let pending = 0;
let busyTimer = null;

function busyStart() {
  if (pending++ === 0)
    busyTimer = setTimeout(() => document.documentElement.classList.add("busy"), BUSY_DELAY_MS);
}

function busyEnd() {
  if (--pending === 0) {
    clearTimeout(busyTimer);
    document.documentElement.classList.remove("busy");
  }
}

async function api(path) {
  busyStart();
  try {
    return await fetchJson(path);
  } finally {
    busyEnd();
  }
}

async function fetchJson(path) {
  const response = await fetch(`${API}/${path}`, { headers: { Accept: "application/json" } });
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`;
    try {
      const body = await response.json();
      if (body.message) message = body.message;
    } catch (_) { /* not JSON */ }
    throw new Error(message);
  }
  return response.json();
}

function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === undefined || v === null) continue;
    if (k === "class") e.className = v;
    else e.setAttribute(k, v);
  }
  for (const c of children) if (c !== null && c !== undefined) e.append(c);
  return e;
}

// --- Rows -------------------------------------------------------------------

function renderSpans(row, spans) {
  row.replaceChildren();
  for (const s of spans) {
    const span = el("span", { class: s.c }, s.t);
    if (s.r) span.dataset.ref = s.r;
    if (s.c && s.c.split(" ").includes("grp") && (s.t === "\u2192" || s.t === "\u21b3"))
      span.classList.add("arrow");
    row.append(span);
  }
}

// Ocean-style knobs (as Aletheia.GUI's darkTree{Collapsed,Expanded}Icon.png).
const SVG_NS = "http://www.w3.org/2000/svg";
const KNOB_PIXELS = {
  collapsed: [
    "e", 7, 6, 1, 1, "k", 8, 6, 2, 1, "e", 10, 6, 1, 1,
    "e", 6, 7, 1, 1, "k", 7, 7, 4, 1, "e", 11, 7, 1, 1,
    "k", 6, 8, 2, 2, "h", 8, 8, 2, 2, "k", 10, 8, 6, 2,
    "e", 6, 10, 1, 1, "k", 7, 10, 4, 1, "e", 11, 10, 1, 1,
    "e", 7, 11, 1, 1, "k", 8, 11, 2, 1, "e", 10, 11, 1, 1,
  ],
  expanded: [
    "e", 7, 6, 1, 1, "k", 8, 6, 2, 1, "e", 10, 6, 1, 1,
    "e", 6, 7, 1, 1, "k", 7, 7, 4, 1, "e", 11, 7, 1, 1,
    "k", 6, 8, 2, 2, "h", 8, 8, 2, 2, "k", 10, 8, 2, 2,
    "e", 6, 10, 1, 1, "k", 7, 10, 4, 1, "e", 11, 10, 1, 1,
    "e", 7, 11, 1, 1, "k", 8, 11, 2, 1, "e", 10, 11, 1, 1,
    "k", 8, 12, 2, 4,
  ],
};

function knobSvg(state) {
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("width", "18");
  svg.setAttribute("height", "18");
  svg.setAttribute("viewBox", "0 0 18 18");
  svg.setAttribute("shape-rendering", "crispEdges");
  const p = KNOB_PIXELS[state];
  for (let i = 0; i < p.length; i += 5) {
    const r = document.createElementNS(SVG_NS, "rect");
    r.setAttribute("class", p[i]);
    r.setAttribute("x", p[i + 1]);
    r.setAttribute("y", p[i + 2]);
    r.setAttribute("width", p[i + 3]);
    r.setAttribute("height", p[i + 4]);
    svg.append(r);
  }
  return svg;
}

// Per <li>: what it shows and where its children come from.
const info = new WeakMap();

function makeNode(node, level) {
  const li = el("li", { role: "treeitem" });
  const row = el("div", { class: "row" });
  li.append(row);
  const data = { node, level, children: null, loading: null };
  info.set(li, data);
  switch (node.type) {
    case "statement":
      li.dataset.uuid = node.uuid;
      renderSpans(row, node.spans);
      if (node.context) data.children = { context: node.uuid, prefix: null };
      break;
    case "group":
      li.dataset.group = node.prefix;
      if (node.statement) li.dataset.uuid = node.statement;
      renderSpans(row, node.collapsed);
      data.children = { context: level.context, prefix: node.prefix };
      break;
    case "consequent":
      li.classList.add("consequent");
      renderSpans(row, node.spans);
      break;
  }
  if (data.children) {
    li.setAttribute("aria-expanded", "false");
    const knob = el("span", { class: "knob", "aria-hidden": "true" });
    knob.append(knobSvg("collapsed"));
    li.prepend(knob);
  }
  return li;
}

// --- Loading ------------------------------------------------------------------

function levelUrl(level, offset) {
  const q = new URLSearchParams({ offset, limit: PAGE });
  if (level.prefix) q.set("prefix", level.prefix);
  const base = level.context ? `contexts/${level.context}/children` : "roots";
  return `${base}?${q}`;
}

/** Fills a list with all of a level's rows, page after page. */
async function fill(ul, level) {
  // A blank row meanwhile, like the GUI's EmptyContextJTreeNode.
  const placeholder = el("li", { class: "empty" }, el("div", { class: "row" }));
  ul.replaceChildren(placeholder);
  busyStart(); // one wait for all the pages
  try {
    let offset = 0;
    for (;;) {
      const page = await api(levelUrl(level, offset));
      for (const node of page.items) placeholder.before(makeNode(node, level));
      if (!page.hasMore) break;
      offset += PAGE;
    }
    placeholder.remove();
  } catch (e) {
    placeholder.replaceChildren(el("div", { class: "row error" }, `\u2715 ${e.message}`));
    throw e;
  } finally {
    busyEnd();
  }
}

function childList(li) {
  const data = info.get(li);
  if (!data.loading) {
    const ul = el("ul", { role: "group", hidden: "" });
    li.append(ul);
    data.loading = fill(ul, data.children);
    data.loading.catch(() => { data.loading = null; ul.remove(); });
  }
  return data.loading.then(() => li.querySelector(":scope > ul"));
}

function isExpandable(li) { return !!info.get(li)?.children; }
function isExpanded(li) { return li.getAttribute("aria-expanded") === "true"; }

async function setExpanded(li, expanded) {
  if (!isExpandable(li) || isExpanded(li) === expanded) return;
  const data = info.get(li);
  li.setAttribute("aria-expanded", String(expanded));
  li.querySelector(":scope > .knob").replaceChildren(knobSvg(expanded ? "expanded" : "collapsed"));
  if (data.node.type === "group")
    renderSpans(li.querySelector(":scope > .row"), expanded ? data.node.expanded : data.node.collapsed);
  let ul = li.querySelector(":scope > ul");
  if (expanded && !ul) {
    // Show the blank row while loading.
    const pending = childList(li);
    ul = li.querySelector(":scope > ul");
    if (ul) ul.hidden = false;
    await pending.catch(() => {
      li.setAttribute("aria-expanded", "false");
      li.querySelector(":scope > .knob").replaceChildren(knobSvg("collapsed"));
      if (data.node.type === "group") renderSpans(li.querySelector(":scope > .row"), data.node.collapsed);
    });
    return;
  }
  if (ul) ul.hidden = !expanded;
}

function toggle(li) { return setExpanded(li, !isExpanded(li)); }

// --- Selection ------------------------------------------------------------------

let selected = null;

function select(li, { scroll = false } = {}) {
  if (selected) {
    selected.querySelector(":scope > .row").classList.remove("sel");
    selected.removeAttribute("aria-selected");
  }
  selected = li;
  if (!li) return;
  li.querySelector(":scope > .row").classList.add("sel");
  li.setAttribute("aria-selected", "true");
  if (scroll) li.querySelector(":scope > .row").scrollIntoView({ block: "nearest", inline: "nearest" });
  const uuid = info.get(li)?.node.type === "statement" ? li.dataset.uuid : null;
  const hash = uuid ? `#/s/${uuid}` : "";
  if (location.hash !== hash) history.replaceState(null, "", hash || location.pathname + location.search);
}

function visibleNodes() {
  return [...rootsEl.querySelectorAll("li")].filter((li) => !li.classList.contains("empty") && li.offsetParent !== null);
}

// --- Revealing a statement (clicking a reference, or a #/s/<uuid> link) ---

let revealCount = 0;

async function reveal(uuid) {
  busyStart(); // one wait for the whole way down
  try {
    await revealSteps(uuid);
  } finally {
    busyEnd();
  }
}

async function revealSteps(uuid) {
  const mine = ++revealCount;
  let steps;
  try {
    steps = await api(`statements/${uuid}/path`);
  } catch (e) {
    console.warn(`Cannot reveal ${uuid}: ${e.message}`);
    return;
  }
  let ul = rootsEl;
  await rootsLoaded;
  for (let i = 0; i < steps.length; i++) {
    if (mine !== revealCount) return; // superseded
    const step = steps[i];
    const li = [...ul.children].find((c) =>
      step.group !== undefined && step.group !== null
        ? info.get(c)?.node.type === "group" && c.dataset.group === step.group
        : info.get(c)?.node.type === "statement" && c.dataset.uuid === step.statement);
    if (!li) return;
    if (i === steps.length - 1) {
      select(li, { scroll: true });
      return;
    }
    await setExpanded(li, true);
    ul = li.querySelector(":scope > ul");
    if (!ul) return;
  }
}

// --- Events ---------------------------------------------------------------------

treeEl.addEventListener("click", (ev) => {
  const ref = ev.target.closest("[data-ref]");
  if (ref) {
    location.hash = `#/s/${ref.dataset.ref}`;
    return;
  }
  const li = ev.target.closest("li");
  if (!li || li.classList.contains("empty")) return;
  if (ev.target.closest(".knob") || ev.target.closest(".arrow")) {
    toggle(li);
    return;
  }
  if (ev.target.closest(".row")) select(li);
});

treeEl.addEventListener("dblclick", (ev) => {
  if (ev.target.closest("[data-ref]") || ev.target.closest(".knob")) return;
  const li = ev.target.closest("li");
  if (li && ev.target.closest(".row")) toggle(li);
});

treeEl.addEventListener("mousedown", (ev) => {
  // Keep text selection from double clicks off the rows.
  if (ev.detail > 1) ev.preventDefault();
});

treeEl.addEventListener("keydown", (ev) => {
  const nodes = visibleNodes();
  if (nodes.length === 0) return;
  const i = selected ? nodes.indexOf(selected) : -1;
  const go = (j) => select(nodes[Math.max(0, Math.min(nodes.length - 1, j))], { scroll: true });
  const pageRows = Math.max(1, Math.floor(window.innerHeight / 23) - 1);
  switch (ev.key) {
    case "ArrowDown": go(i + 1); break;
    case "ArrowUp": go(i < 0 ? 0 : i - 1); break;
    case "PageDown": go(i + pageRows); break;
    case "PageUp": go(i - pageRows); break;
    case "Home": go(0); break;
    case "End": go(nodes.length - 1); break;
    case "ArrowRight":
      if (!selected) go(0);
      else if (isExpandable(selected) && !isExpanded(selected)) setExpanded(selected, true);
      else if (isExpanded(selected)) go(i + 1);
      break;
    case "ArrowLeft":
      if (!selected) go(0);
      else if (isExpanded(selected)) setExpanded(selected, false);
      else {
        const parent = selected.parentElement.closest("li");
        if (parent) select(parent, { scroll: true });
      }
      break;
    case "Enter":
      if (selected) toggle(selected);
      break;
    default:
      return;
  }
  ev.preventDefault();
});

function route() {
  const m = location.hash.match(/^#\/s\/([0-9a-fA-F-]{36})$/);
  if (m && !(selected && selected.dataset.uuid === m[1] && info.get(selected)?.node.type === "statement"))
    reveal(m[1]);
}

window.addEventListener("hashchange", route);

const rootsLoaded = fill(rootsEl, { context: null, prefix: null }).catch(() => {});
route();
