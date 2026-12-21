// Minimal client for the Aletheia navigation API (/api/v1).
// No dependencies, no build step. The tree loads lazily; the selected
// statement is kept in the URL hash (#/s/<uuid>) so it can be bookmarked.
"use strict";

const PAGE_SIZE = 50;
const API = "api/v1"; // relative: works behind a reverse proxy path prefix

// ---------------------------------------------------------------- helpers

async function api(path) {
  const response = await fetch(`${API}${path}`, { headers: { Accept: "application/json" } });
  let body = null;
  try { body = await response.json(); } catch { /* not JSON */ }
  if (!response.ok) throw new Error((body && body.message) || `HTTP ${response.status}`);
  return body;
}

/** Tiny element builder: el("a", {href: "#", className: "x"}, "text", child...). */
function el(tag, props = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k in e && k !== "role") e[k] = v;
    else e.setAttribute(k, v);
  }
  for (const c of children) if (c !== null && c !== undefined) e.append(c);
  return e;
}

const statementHref = (uuid) => `#/s/${uuid}`;
const displayName = (s) => s.identifier ?? s.hexRef;

// Identifiers as the core defines them: dot-separated [_a-zA-Z][_a-zA-Z0-9]* names.
const IDENTIFIER_RE = /[_a-zA-Z][_a-zA-Z0-9]*(?:\.[_a-zA-Z][_a-zA-Z0-9]*)*/g;

/** Renders a TermDoc, turning the identifiers it references into links. */
function termNode(termDoc) {
  const links = new Map(termDoc.refs.filter((r) => r.identifier).map((r) => [r.identifier, r.uuid]));
  const span = el("span");
  const text = termDoc.text;
  let last = 0;
  for (const m of text.matchAll(IDENTIFIER_RE)) {
    const uuid = links.get(m[0]);
    if (!uuid) continue;
    span.append(text.slice(last, m.index), el("a", { href: statementHref(uuid) }, m[0]));
    last = m.index + m[0].length;
  }
  span.append(text.slice(last));
  return span;
}

function refLink(ref) {
  if (!ref) return null;
  return el("a", { href: statementHref(ref.uuid) }, ref.identifier ?? ref.uuid);
}

// ------------------------------------------------------------------- tree

/**
 * Appends one page of a list to `ul`. `source` is null for the roots or a
 * context uuid; `prefix` selects a namespace group.
 */
async function loadList(ul, source, prefix, offset = 0) {
  const loading = el("li", { className: "loading" }, "Loading…");
  ul.append(loading);
  const params = new URLSearchParams({ offset, limit: PAGE_SIZE });
  if (prefix) params.set("prefix", prefix);
  const path = source ? `/contexts/${source}/children` : "/roots";
  try {
    const page = await api(`${path}?${params}`);
    loading.remove();
    for (const item of page.items) {
      ul.append(item.type === "group" ? groupItem(source, item.prefix) : statementItem(item.statement));
    }
    if (page.items.length === 0 && offset === 0) ul.append(el("li", { className: "loading" }, "(empty)"));
    if (page.hasMore) {
      const more = el("li", { className: "more" });
      more.append(el("button", {
        type: "button",
        onclick: () => { more.remove(); loadList(ul, source, prefix, offset + page.items.length); },
      }, "Load more…"));
      ul.append(more);
    }
  } catch (err) {
    loading.remove();
    ul.append(el("li", { className: "error" }, `Error: ${err.message}`));
  }
}

/** A tree item that can be expanded; `load(ul)` fills its children the first time. */
function expandableItem(li, row, expandable, load) {
  const toggle = el("button", {
    type: "button", className: "toggle", disabled: !expandable,
    "aria-label": "Expand", "aria-expanded": "false",
  }, "▸");
  row.prepend(toggle);
  li.setAttribute("role", "treeitem");
  li.append(row);
  if (!expandable) return li;
  let children = null;
  const flip = (ev) => {
    ev.stopPropagation();
    const open = toggle.getAttribute("aria-expanded") !== "true";
    toggle.setAttribute("aria-expanded", String(open));
    toggle.textContent = open ? "▾" : "▸";
    if (!children) {
      children = el("ul", { role: "group" });
      li.append(children);
      load(children);
    }
    children.hidden = !open;
  };
  toggle.addEventListener("click", flip);
  return li;
}

function groupItem(source, prefix) {
  const li = el("li", { className: "group" });
  const row = el("div", { className: "row" }, el("span", { className: "name" }, prefix));
  // Clicking anywhere on a group row toggles it.
  row.addEventListener("click", () => row.querySelector(".toggle").click());
  return expandableItem(li, row, true, (ul) => loadList(ul, source, prefix));
}

function statementItem(s) {
  const li = el("li", { className: `kind-${s.kind}` });
  li.dataset.uuid = s.uuid;
  const row = el("div", { className: "row", title: `${s.kind}${s.signature ? ` · signature: ${s.signature}` : ""}` },
    el("span", { className: `status ${s.proved ? "proved" : "unproved"}` }, s.proved ? "✓" : "?"),
    el("span", { className: `sig ${s.signature ?? "none"}` }),
    el("span", { className: `name${s.identifier ? "" : " anon"}` }, displayName(s)),
    el("span", { className: "term" }, ": ", s.term.text),
  );
  row.addEventListener("click", () => { location.hash = statementHref(s.uuid); });
  return expandableItem(li, row, !!s.hasChildren, (ul) => loadList(ul, s.uuid, null));
}

function markSelected(uuid) {
  for (const r of document.querySelectorAll(".row.selected")) r.classList.remove("selected");
  for (const li of document.querySelectorAll(`li[data-uuid="${CSS.escape(uuid)}"]`)) {
    li.querySelector(":scope > .row").classList.add("selected");
  }
}

// ----------------------------------------------------------------- detail

const detail = document.getElementById("detail");
let detailRequest = 0;

async function showDetail(uuid) {
  const request = ++detailRequest;
  markSelected(uuid);
  detail.replaceChildren(el("p", { className: "hint" }, "Loading…"));
  try {
    const [d, path] = await Promise.all([api(`/statements/${uuid}`), api(`/statements/${uuid}/path`)]);
    if (request !== detailRequest) return; // a newer selection won the race
    detail.replaceChildren(...renderDetail(d, path));
  } catch (err) {
    if (request === detailRequest) detail.replaceChildren(el("p", { className: "error" }, `Error: ${err.message}`));
  }
}

function renderDetail(d, path) {
  const s = d.summary;
  const crumbs = el("div", { className: "crumbs" });
  path.forEach((p, i) => {
    if (i > 0) crumbs.append(el("span", { className: "sep" }, "›"));
    crumbs.append(i === path.length - 1 ? displayName(p) : el("a", { href: statementHref(p.uuid) }, displayName(p)));
  });

  const badges = el("div", { className: "badges" },
    el("span", { className: "badge" }, s.kind),
    el("span", { className: `badge ${s.proved ? "proved" : "unproved"}` }, s.proved ? "proved" : "not proved"),
    s.signature ? el("span", { className: "badge" }, `signature: ${s.signature}`) : null,
  );

  const rows = [];
  const row = (label, value, code = false) => {
    if (value === undefined || value === null) return;
    rows.push(el("dt", {}, label), el("dd", { className: code ? "code" : "" }, value));
  };
  row("Term", termNode(s.term), true);
  if (d.consequent) row("Consequent", termNode(d.consequent), true);
  if (d.order !== undefined) row("Order", String(d.order));
  if (d.value) row("Value", termNode(d.value), true);
  row("Value proof", refLink(d.valueProof));
  row("General", refLink(d.general));
  if (d.instance) row("Instance", termNode(d.instance), true);
  row("Instance proof", refLink(d.instanceProof));
  row("Declaration", refLink(d.declaration));
  row("Context", refLink(d.context));
  row("Reference", s.hexRef, true);
  row("UUID", el("span", { className: "uuid" }, s.uuid));

  return [crumbs, el("h2", { className: s.identifier ? "" : "anon" }, displayName(s)), badges, el("dl", {}, ...rows)];
}

// ------------------------------------------------------------------ start

function route() {
  const m = location.hash.match(/^#\/s\/([0-9a-fA-F-]{36})$/);
  if (m) showDetail(m[1]);
}

window.addEventListener("hashchange", route);
loadList(document.getElementById("roots"), null, null).then(route);
