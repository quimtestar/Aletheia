// Aletheia web client: the context tree, drawn like the desktop GUI's
// ContextJTree, and, if the server is configured with a catalog context, that
// context's catalog, drawn like CatalogJTree, in a second pane. Rows come
// pre-rendered from the server (/api/v1/tree) as styled spans; this script
// only builds and drives the trees.
"use strict";

const API = "api/v1";
const PAGE = 200;

// --- Requests -----------------------------------------------------------------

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

async function busy(promise) {
  busyStart();
  try {
    return await promise;
  } finally {
    busyEnd();
  }
}

async function api(path) {
  return busy(fetchJson(path));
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

// --- A JTree-like view ------------------------------------------------------------

/**
 * A lazily loaded tree in an element (`.tree`, holding a `<ul>`), with JTree
 * behaviour: knobs, selection, double click and keyboard. What it shows comes
 * from `spec`:
 *   url(level, offset)   API path of a page of a level's rows
 *   item(node, level)    { attrs, spans, expandedSpans?, children: level|null, rowClass? }
 *   onSelect(li, node)   optional, after selecting a row
 *   onRowClick(li, node) optional, a click on a row (not on a knob or a reference)
 *   onRef(uuid)          optional, a click on a reference
 */
class TreeView {
  constructor(element, spec) {
    this.el = element;
    this.rootUl = element.querySelector(":scope > ul");
    this.spec = spec;
    this.info = new WeakMap();
    this.selected = null;
    this.loaded = null;
    element.addEventListener("click", (ev) => this.onClick(ev));
    element.addEventListener("dblclick", (ev) => this.onDblClick(ev));
    element.addEventListener("mousedown", (ev) => { if (ev.detail > 1) ev.preventDefault(); });
    element.addEventListener("keydown", (ev) => this.onKey(ev));
  }

  load(rootLevel) {
    this.loaded = this.fill(this.rootUl, rootLevel).catch(() => {});
    return this.loaded;
  }

  /** Shows fixed top-level rows instead of loading them. */
  loadStatic(nodes) {
    this.rootUl.replaceChildren(...nodes.map((node) => this.makeNode(node, null)));
    this.loaded = Promise.resolve();
    return this.loaded;
  }

  makeNode(node, level) {
    const item = this.spec.item(node, level);
    const li = el("li", { role: "treeitem", ...item.attrs });
    if (item.rowClass) li.classList.add(...item.rowClass.split(" "));
    const row = el("div", { class: "row" });
    if (item.title) row.title = item.title;
    li.append(row);
    renderSpans(row, item.spans);
    this.info.set(li, { node, item, loading: null });
    if (item.children) {
      li.setAttribute("aria-expanded", "false");
      const knob = el("span", { class: "knob", "aria-hidden": "true" });
      knob.append(knobSvg("collapsed"));
      li.prepend(knob);
    }
    return li;
  }

  /** Fills a list with all of a level's rows, page after page. */
  async fill(ul, level) {
    // A blank row meanwhile, like the GUI's empty tree nodes.
    const placeholder = el("li", { class: "empty" }, el("div", { class: "row" }));
    ul.replaceChildren(placeholder);
    busyStart(); // one wait for all the pages
    try {
      let offset = 0;
      for (;;) {
        const page = await api(this.spec.url(level, offset));
        for (const node of page.items) placeholder.before(this.makeNode(node, level));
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

  childList(li) {
    const data = this.info.get(li);
    if (!data.loading) {
      const ul = el("ul", { role: "group", hidden: "" });
      li.append(ul);
      data.loading = this.fill(ul, data.item.children);
      data.loading.catch(() => { data.loading = null; ul.remove(); });
    }
    return data.loading.then(() => li.querySelector(":scope > ul"));
  }

  isExpandable(li) { return !!this.info.get(li)?.item.children; }
  isExpanded(li) { return li.getAttribute("aria-expanded") === "true"; }

  renderState(li, expanded) {
    const { item } = this.info.get(li);
    li.setAttribute("aria-expanded", String(expanded));
    li.querySelector(":scope > .knob").replaceChildren(knobSvg(expanded ? "expanded" : "collapsed"));
    if (item.expandedSpans)
      renderSpans(li.querySelector(":scope > .row"), expanded ? item.expandedSpans : item.spans);
  }

  async setExpanded(li, expanded) {
    if (!this.isExpandable(li) || this.isExpanded(li) === expanded) return;
    this.renderState(li, expanded);
    let ul = li.querySelector(":scope > ul");
    if (expanded && !ul) {
      const pending = this.childList(li);
      ul = li.querySelector(":scope > ul");
      if (ul) ul.hidden = false; // shows the blank row while loading
      await pending.catch(() => this.renderState(li, false));
      return;
    }
    if (ul) ul.hidden = !expanded;
  }

  toggle(li) { return this.setExpanded(li, !this.isExpanded(li)); }

  select(li, { scroll = false } = {}) {
    if (this.selected) {
      this.selected.querySelector(":scope > .row").classList.remove("sel");
      this.selected.removeAttribute("aria-selected");
    }
    this.selected = li;
    if (!li) return;
    const row = li.querySelector(":scope > .row");
    row.classList.add("sel");
    li.setAttribute("aria-selected", "true");
    if (scroll) this.scrollTo(row);
    this.spec.onSelect?.(li, this.info.get(li)?.node);
  }

  /**
   * Brings a row into view: vertically as needed, horizontally only if its
   * start is out of sight, leaving room for its knob (rows are often wider
   * than the pane).
   */
  scrollTo(row) {
    const left = this.el.scrollLeft;
    row.scrollIntoView({ block: "nearest", inline: "nearest" });
    this.el.scrollLeft = left;
    const pane = this.el.getBoundingClientRect();
    const start = row.getBoundingClientRect().left;
    const margin = 30;
    if (start < pane.left + margin || start > pane.right - 4 * margin)
      this.el.scrollLeft += start - pane.left - margin;
  }

  /** The direct child of `ul` showing `node` for which `match(node)` holds. */
  find(ul, match) {
    return [...ul.children].find((c) => { const d = this.info.get(c); return d && match(d.node); });
  }

  visibleNodes() {
    return [...this.rootUl.querySelectorAll("li")].filter((li) => this.info.has(li) && li.offsetParent !== null);
  }

  onClick(ev) {
    const ref = ev.target.closest("[data-ref]");
    if (ref && this.spec.onRef) {
      this.spec.onRef(ref.dataset.ref);
      return;
    }
    const li = ev.target.closest("li");
    if (!li || !this.info.has(li)) return;
    if (ev.target.closest(".knob") || ev.target.closest(".arrow")) {
      this.toggle(li);
      return;
    }
    if (ev.target.closest(".row")) {
      this.select(li);
      this.spec.onRowClick?.(li, this.info.get(li).node);
    }
  }

  onDblClick(ev) {
    if (ev.target.closest("[data-ref]") || ev.target.closest(".knob")) return;
    const li = ev.target.closest("li");
    if (li && this.info.has(li) && ev.target.closest(".row")) this.toggle(li);
  }

  onKey(ev) {
    const nodes = this.visibleNodes();
    if (nodes.length === 0) return;
    const sel = this.selected;
    const i = sel ? nodes.indexOf(sel) : -1;
    const go = (j) => this.select(nodes[Math.max(0, Math.min(nodes.length - 1, j))], { scroll: true });
    const pageRows = Math.max(1, Math.floor(this.el.clientHeight / 23) - 1);
    switch (ev.key) {
      case "ArrowDown": go(i + 1); break;
      case "ArrowUp": go(i < 0 ? 0 : i - 1); break;
      case "PageDown": go(i + pageRows); break;
      case "PageUp": go(i - pageRows); break;
      case "Home": go(0); break;
      case "End": go(nodes.length - 1); break;
      case "ArrowRight":
        if (!sel) go(0);
        else if (this.isExpandable(sel) && !this.isExpanded(sel)) this.setExpanded(sel, true);
        else if (this.isExpanded(sel)) go(i + 1);
        break;
      case "ArrowLeft":
        if (!sel) go(0);
        else if (this.isExpanded(sel)) this.setExpanded(sel, false);
        else {
          const parent = sel.parentElement.closest("li");
          if (parent) this.select(parent, { scroll: true });
        }
        break;
      case "Enter":
        if (sel) {
          this.toggle(sel);
          this.spec.onRowClick?.(sel, this.info.get(sel).node);
        }
        break;
      default:
        return;
    }
    ev.preventDefault();
  }
}

// --- The context tree (ContextJTree) -----------------------------------------------

const contextTree = new TreeView(document.getElementById("tree"), {
  url(level, offset) {
    const q = new URLSearchParams({ offset, limit: PAGE });
    if (level.prefix) q.set("prefix", level.prefix);
    const base = level.context ? `contexts/${level.context}/children` : "roots";
    return `tree/${base}?${q}`;
  },
  item(node, level) {
    switch (node.type) {
      case "statement":
        return {
          attrs: { "data-uuid": node.uuid },
          spans: node.spans,
          children: node.context ? { context: node.uuid, prefix: null } : null,
        };
      case "group":
        return {
          attrs: { "data-group": node.prefix, "data-uuid": node.statement },
          spans: node.collapsed,
          expandedSpans: node.expanded,
          children: { context: level.context, prefix: node.prefix },
        };
      default: // consequent
        return { attrs: {}, spans: node.spans, children: null, rowClass: "consequent" };
    }
  },
  onSelect(li, node) {
    const hash = node?.type === "statement" ? `#/s/${node.uuid}` : "";
    if (location.hash !== hash) history.replaceState(null, "", hash || location.pathname + location.search);
  },
  onRef(uuid) {
    showStatement(uuid);
  },
});

/** Selects a statement in the context tree, opening the way down to it. */
function showStatement(uuid) {
  const hash = `#/s/${uuid}`;
  if (location.hash === hash) reveal(uuid);
  else location.hash = hash; // → route() → reveal(), and the back button works
}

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
    steps = await api(`tree/statements/${uuid}/path`);
  } catch (e) {
    console.warn(`Cannot reveal ${uuid}: ${e.message}`);
    return;
  }
  let ul = contextTree.rootUl;
  await contextTree.loaded;
  for (let i = 0; i < steps.length; i++) {
    if (mine !== revealCount) return; // superseded
    const step = steps[i];
    const li = contextTree.find(ul, step.group != null
      ? (n) => n.type === "group" && n.prefix === step.group
      : (n) => n.type === "statement" && n.uuid === step.statement);
    if (!li) return;
    if (i === steps.length - 1) {
      contextTree.select(li, { scroll: true });
      return;
    }
    await contextTree.setExpanded(li, true);
    ul = li.querySelector(":scope > ul");
    if (!ul) return;
  }
}

function route() {
  const m = location.hash.match(/^#\/s\/([0-9a-fA-F-]{36})$/);
  const sel = contextTree.selected;
  if (m && !(sel && contextTree.info.get(sel)?.node.type === "statement" && sel.dataset.uuid === m[1]))
    reveal(m[1]);
}

window.addEventListener("hashchange", route);

// --- The catalog (CatalogJTree) ----------------------------------------------------

function startCatalog(contextUuid) {
  const catalogEl = document.getElementById("catalog");
  const catalog = new TreeView(catalogEl, {
    url(level, offset) {
      const q = new URLSearchParams({ offset, limit: PAGE });
      if (level.prefix) q.set("prefix", level.prefix);
      return `tree/contexts/${contextUuid}/catalog?${q}`;
    },
    item(node) {
      // The root catalog: the GUI's RootCatalogJTreeNodeRenderer, an asterism.
      if (node.type === "root")
        return { attrs: {}, spans: [{ t: "\u2042", c: "expand" }], title: "", children: { prefix: null }, rowClass: "cat" };
      return {
        attrs: { "data-prefix": node.prefix, "data-uuid": node.statement },
        spans: node.spans,
        title: node.prefix,
        children: node.hasChildren ? { prefix: node.prefix } : null,
        rowClass: node.statement ? "cat linked" : "cat",
      };
    },
    // As in the GUI: clicking a catalog entry selects its statement in the context tree.
    onRowClick(li, node) {
      if (node.statement) showStatement(node.statement);
    },
  });
  catalogEl.hidden = false;
  document.getElementById("divider").hidden = false;
  document.getElementById("panes").classList.add("with-catalog");
  catalog.loadStatic([{ type: "root" }]);
  catalog.setExpanded(catalog.rootUl.firstElementChild, true);
}

// --- The two panes and their divider (like the GUI's one-touch-expandable split panes) ---

const panes = document.getElementById("panes");
const divider = document.getElementById("divider");
const stacked = window.matchMedia("(max-width: 760px), (orientation: portrait)");

// Per layout (side by side, stacked): the first pane's share and which pane,
// if any, is collapsed ("first" or "second"). Remembered by the browser.
function splitKey() { return stacked.matches ? "aletheia.split.stacked" : "aletheia.split.side"; }

function loadSplit() {
  try {
    const v = JSON.parse(localStorage.getItem(splitKey()));
    if (v && v.split > 0 && v.split < 1) return { split: v.split, collapsed: v.collapsed ?? null };
  } catch (_) { /* old or bad value */ }
  return { split: 0.65, collapsed: null };
}

let split = loadSplit();

function applySplit(save = true) {
  panes.style.setProperty("--split", `${split.split * 100}%`);
  panes.classList.toggle("collapsed-first", split.collapsed === "first");
  panes.classList.toggle("collapsed-second", split.collapsed === "second");
  if (save) localStorage.setItem(splitKey(), JSON.stringify(split));
}

// The arrows, as JSplitPane's one-touch buttons: towards a collapsed pane it
// restores the previous position; otherwise it collapses the pane it points to.
document.getElementById("to-first").addEventListener("click", () => {
  split.collapsed = split.collapsed === "second" ? null : "first";
  applySplit();
});

document.getElementById("to-second").addEventListener("click", () => {
  split.collapsed = split.collapsed === "first" ? null : "second";
  applySplit();
});

divider.addEventListener("pointerdown", (ev) => {
  if (ev.target.closest("button")) return;
  divider.setPointerCapture(ev.pointerId);
  divider.classList.add("dragging");
  ev.preventDefault();
});

divider.addEventListener("pointermove", (ev) => {
  if (!divider.hasPointerCapture(ev.pointerId)) return;
  const r = panes.getBoundingClientRect();
  const f = stacked.matches ? (ev.clientY - r.top) / r.height : (ev.clientX - r.left) / r.width;
  split = { split: Math.max(0.1, Math.min(0.9, f)), collapsed: null };
  applySplit();
});

for (const type of ["pointerup", "pointercancel"])
  divider.addEventListener(type, () => divider.classList.remove("dragging"));

stacked.addEventListener("change", () => { split = loadSplit(); applySplit(false); });
applySplit(false);

// --- Start ---------------------------------------------------------------------------

contextTree.load({ context: null, prefix: null });
route();
fetchJson("client")
  .then((config) => { if (config.catalogContext) startCatalog(config.catalogContext); })
  .catch((e) => console.warn(`No client configuration: ${e.message}`));
