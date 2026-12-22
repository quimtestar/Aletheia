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
 *   label(node)          a row's name in the crumbs once entered
 *   topLabel             the crumb of the whole tree
 *   singleRoot           the tree has one top row, standing for the whole
 *                        tree: its label is the first crumb (no topLabel),
 *                        and entering it is showing the whole tree
 *
 * A row can be "entered" (long press, or right click): the view then shows
 * only its subtree, with the way back up as crumbs above it. Meant for small
 * screens, where depth eats the width.
 */
const coarsePointer = window.matchMedia("(pointer: coarse)");

// When a second finger last touched the screen (a pinch to zoom, say): a
// long press is one finger only. Tracked on the whole page, as the second
// finger can land anywhere.
let multiTouchAt = -Infinity;
const touchesDown = new Set();
document.addEventListener("pointerdown", (ev) => {
  if (ev.pointerType !== "touch") return;
  touchesDown.add(ev.pointerId);
  if (touchesDown.size > 1) multiTouchAt = performance.now();
}, true);
for (const type of ["pointerup", "pointercancel"])
  document.addEventListener(type, (ev) => touchesDown.delete(ev.pointerId), true);
document.addEventListener("touchstart", (ev) => {
  if (ev.touches.length > 1) multiTouchAt = performance.now();
}, { capture: true, passive: true });

// The rows entered, for the browser's back button: each entry restores the
// previous one. The browser's entries outlive the page (a reload) and
// focusHistory doesn't, so they tell which load of the page they belong to:
// the depth of those of a former one means nothing now.
const focusHistory = [];
const PAGE_LOAD = `${performance.timeOrigin}`;

/** The state of a browser's history entry at the present depth of rows entered. */
function focusState() {
  return { aletheiaFocus: focusHistory.length, aletheiaLoad: PAGE_LOAD };
}

window.addEventListener("popstate", (ev) => {
  const depth = ev.state?.aletheiaLoad === PAGE_LOAD ? ev.state.aletheiaFocus : 0;
  while (focusHistory.length > depth) {
    const { view, previous } = focusHistory.pop();
    view.applyFocus(previous);
  }
  // Going forward doesn't enter the row again: the entry is now at this depth.
  history.replaceState(focusState(), "");
});
history.replaceState(focusState(), "");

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
    this.focus = null;
    this.crumbs = element.querySelector(":scope > .crumbs");
    this.listenToEnterGestures();
  }

  // --- Entering a row -------------------------------------------------------

  listenToEnterGestures() {
    const LONG_PRESS_MS = 550;
    let timer = null;
    let start = null;
    const cancel = () => { clearTimeout(timer); timer = null; };
    const target = (ev) => {
      const li = ev.target.closest("li");
      return li && this.info.has(li) && this.isExpandable(li) && ev.target.closest(".row") ? li : null;
    };
    // Touch: our own long press (iOS fires no contextmenu).
    this.el.addEventListener("pointerdown", (ev) => {
      // A new press: the click after the last long press, if any, has passed
      // (browsers may send none).
      if (ev.isPrimary) this.suppressClick = false;
      if (ev.pointerType !== "touch") return;
      cancel();
      if (touchesDown.size > 1) return; // a second finger: not a long press
      const li = target(ev);
      if (!li) return;
      start = { x: ev.clientX, y: ev.clientY, at: performance.now() };
      timer = setTimeout(() => {
        timer = null;
        // Another finger came meanwhile (anywhere on the page): a pinch.
        if (multiTouchAt >= start.at || touchesDown.size > 1) return;
        this.suppressClick = true;
        this.select(li);
        this.enter(li);
      }, LONG_PRESS_MS);
    });
    this.el.addEventListener("pointermove", (ev) => {
      if (timer && start && Math.hypot(ev.clientX - start.x, ev.clientY - start.y) > 10) cancel();
    });
    for (const type of ["pointerup", "pointercancel"]) this.el.addEventListener(type, cancel);
    // Mouse: right click.
    this.el.addEventListener("contextmenu", (ev) => {
      const li = target(ev);
      if (!li) return;
      ev.preventDefault();
      // Touch: handled by the long press (and none after a pinch).
      if (ev.pointerType === "touch" || this.suppressClick || performance.now() - multiTouchAt < 1500) return;
      this.select(li);
      this.enter(li);
    });
  }

  /** Shows only `li`'s subtree (null: the whole tree), remembering it in the browser's history. */
  enter(li) {
    if (li && this.isSingleRoot(li)) li = null;
    if (li === this.focus) return;
    focusHistory.push({ view: this, previous: this.focus });
    history.pushState(focusState(), "");
    this.applyFocus(li);
    if (li) this.setExpanded(li, true);
  }

  isSingleRoot(li) {
    return !!this.spec.singleRoot && li.parentElement === this.rootUl;
  }

  applyFocus(li) {
    for (const e of this.el.querySelectorAll(".focus-path, .focus-root")) e.classList.remove("focus-path", "focus-root");
    this.focus = li && li.isConnected && this.el.contains(li) ? li : null;
    this.el.classList.toggle("focused", !!this.focus);
    if (!this.crumbs) return;
    if (!this.focus) {
      this.crumbs.hidden = true;
      this.crumbs.replaceChildren();
      return;
    }
    this.focus.classList.add("focus-root");
    const ancestors = [];
    for (let a = this.focus.parentElement.closest("li"); a && this.el.contains(a); a = a.parentElement.closest("li")) {
      a.classList.add("focus-path");
      ancestors.unshift(a);
    }
    // With a single root row, its crumb is the first one, for the whole tree.
    const top = this.spec.singleRoot && ancestors.length ? ancestors.shift() : null;
    const crumb = (text, target) => {
      const b = el("button", { type: "button", class: "crumb" }, text);
      b.addEventListener("click", () => this.enter(target));
      return b;
    };
    const sep = () => el("span", { class: "sep" }, " \u203a ");
    const label = (a) => this.spec.label?.(this.info.get(a).node) ?? "";
    this.crumbs.replaceChildren(
      crumb(top ? label(top) : this.spec.topLabel ?? "\u2302", null),
      ...ancestors.flatMap((a) => [sep(), crumb(label(a), a)]),
      sep(),
      el("span", { class: "here" }, label(this.focus)),
    );
    this.crumbs.title = [...(top ? [top] : []), ...ancestors, this.focus].map(label).join(" \u203a ");
    this.crumbs.hidden = false;
    // One line: scrolled to its end, where the row entered is.
    this.crumbs.scrollLeft = this.crumbs.scrollWidth;
    this.el.scrollTop = 0;
    this.el.scrollLeft = 0;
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

  /**
   * Loads a row's children, once: resolves when they are there. If it fails,
   * the list is left showing the error, and the next call tries again.
   */
  loadChildren(li) {
    const data = this.info.get(li);
    if (!data.loading) {
      li.querySelector(":scope > ul")?.remove(); // of a failed attempt
      const ul = el("ul", { role: "group" });
      li.append(ul);
      data.loading = this.fill(ul, data.item.children).catch(() => { data.loading = null; });
    }
    return data.loading;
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

  /** When expanding, resolves once the children are loaded (or have failed to). */
  async setExpanded(li, expanded) {
    if (!this.isExpandable(li)) return;
    if (this.isExpanded(li) !== expanded) {
      this.renderState(li, expanded);
      const ul = li.querySelector(":scope > ul");
      if (ul) ul.hidden = !expanded;
    }
    // Even if already expanded: it may be still loading, or have failed.
    if (expanded) await this.loadChildren(li);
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
    if (this.suppressClick) {
      this.suppressClick = false;
      return;
    }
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
      // On touch screens, a tap on the selected row expands or collapses it
      // (double taps are awkward there).
      if (li === this.selected && coarsePointer.matches) this.toggle(li);
      this.select(li);
      this.spec.onRowClick?.(li, this.info.get(li).node);
    }
  }

  onDblClick(ev) {
    // Touch screens: the second tap already toggled the row (see onClick).
    if (coarsePointer.matches) return;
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
  label(node) {
    if (node.type === "group") return node.prefix;
    const id = node.spans?.find((sp) => sp.c && sp.c.split(" ").includes("id"));
    return id ? id.t : "";
  },
  onSelect(li, node) {
    const hash = node?.type === "statement" ? `#/s/${node.uuid}` : "";
    if (location.hash !== hash) history.replaceState(history.state, "", hash || location.pathname + location.search);
  },
  onRef(uuid) {
    showStatement(uuid);
  },
});

/** Selects a statement in the context tree, opening the way down to it. */
function showStatement(uuid) {
  const hash = `#/s/${uuid}`;
  if (location.hash === hash) reveal(uuid);
  else {
    // A new history entry (the back button returns to the previous
    // selection), keeping the depth of the rows entered.
    history.pushState(focusState(), "", hash);
    route();
  }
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
      // Out of the row entered: show the whole tree again.
      if (contextTree.focus && !contextTree.focus.contains(li)) contextTree.applyFocus(null);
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

// --- Search by name, among the names visible from the catalog's context ---

function startSearch(contextUuid) {
  const form = document.getElementById("search");
  const input = document.getElementById("search-input");
  const list = document.getElementById("search-results");
  let hits = [];
  let active = -1;
  let timer = null;
  let generation = 0;

  const close = () => { list.hidden = true; active = -1; };
  const setActive = (i) => {
    active = i;
    [...list.children].forEach((li, j) => li.classList.toggle("active", j === i));
    list.children[i]?.scrollIntoView({ block: "nearest" });
  };
  const pick = (hit) => {
    close();
    input.blur();
    showStatement(hit.statement);
  };

  async function run() {
    const q = input.value.trim();
    const mine = ++generation;
    if (!q) { hits = []; close(); return; }
    let found;
    try {
      found = await busy(fetchJson(`tree/contexts/${contextUuid}/search?q=${encodeURIComponent(q)}&limit=50`));
    } catch (_) { return; }
    if (mine !== generation) return; // superseded by a newer query
    hits = found;
    list.replaceChildren(...(hits.length
      ? hits.map((hit) => {
          const li = el("li", { role: "option", title: hit.name });
          renderSpans(li, hit.spans);
          li.addEventListener("click", () => pick(hit));
          return li;
        })
      : [el("li", { class: "none" }, "No name contains \u201c" + q + "\u201d")]));
    list.hidden = false;
    setActive(hits.length ? 0 : -1);
  }

  input.addEventListener("input", () => { clearTimeout(timer); timer = setTimeout(run, 250); });
  input.addEventListener("focus", () => { if (input.value.trim() && list.children.length) list.hidden = false; });
  input.addEventListener("keydown", (ev) => {
    if (ev.key === "ArrowDown" && hits.length) { setActive(Math.min(active + 1, hits.length - 1)); ev.preventDefault(); }
    else if (ev.key === "ArrowUp" && hits.length) { setActive(Math.max(active - 1, 0)); ev.preventDefault(); }
    else if (ev.key === "Escape") { close(); input.blur(); }
  });
  form.addEventListener("submit", async (ev) => {
    ev.preventDefault();
    clearTimeout(timer);
    if (list.hidden || !hits.length) await run();
    if (hits.length) pick(hits[Math.max(active, 0)]);
  });
  // A click or tap elsewhere closes the list.
  document.addEventListener("pointerdown", (ev) => { if (!form.contains(ev.target)) close(); });
  // "/" goes to the search box, as on many sites.
  document.addEventListener("keydown", (ev) => {
    if (ev.key === "/" && document.activeElement !== input && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
      input.focus();
      input.select();
      ev.preventDefault();
    }
  });
  form.hidden = false;
}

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
    label(node) {
      return node.type === "root" ? "\u2042" : node.prefix;
    },
    // The root catalog row (⁂) is the whole catalog: the first crumb.
    singleRoot: true,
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
// --- About (as the GUI's Help/About) ---

const aboutDialog = document.getElementById("about-dialog");
document.getElementById("about").addEventListener("click", () => aboutDialog.showModal());

function setVersion(version) {
  document.getElementById("about-version").textContent = "Version " + (version ?? "*UNKNOWN*");
}

fetchJson("client")
  .then((config) => {
    setVersion(config.version);
    if (config.catalogContext) {
      startCatalog(config.catalogContext);
      startSearch(config.catalogContext);
    }
  })
  .catch((e) => console.warn(`No client configuration: ${e.message}`));
