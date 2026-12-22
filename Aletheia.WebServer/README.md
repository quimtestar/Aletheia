# Aletheia.WebServer

Stand-alone, read-only JSON API to navigate the Aletheia context tree from a
web or mobile client, served with Ktor at `/api/v1`, plus a web client at `/`.

## The database

The server never writes: it reads a BerkeleyDB database that another process
on the same machine (the GUI, a P2P node…) may keep open read-write. BerkeleyDB
JE allows one writer process and any number of read-only ones, but a read-only
environment only sees the database as it was when opened. So the server:

- opens it read-only, on demand, with the first request;
- at most every `refresh_interval` seconds (default 5), compares the last log
  file's name, size and date with those seen when opening; if they changed,
  new requests wait for the ones in progress, and it is closed and reopened.
  However fast the database changes, that is at most one reopening per
  interval, and only while there are requests;
- closes it after `idle_timeout` seconds without requests (default 600), since
  an open reader keeps the writer's cleaner from deleting old log files.

Within a process only one environment can be open on a directory, so a
reopening cannot overlap with the old one: requests wait meanwhile (tens of
milliseconds to about a second, depending on the database and on how much the
writer has logged since its last checkpoint). Aletheia commits without syncing
(`COMMIT_NO_SYNC`), so the writer's changes reach the files, and the server,
when BerkeleyDB flushes its log buffer: usually within seconds.

## Build and run

The build is Gradle-only: it compiles the core Java sources (`Aletheia.Base`,
`Aletheia.BerkeleyDB`, and their dependencies) directly from the sibling
directories, plus the Swing-free `aletheia.gui.contextjtree.sorter` package from
`Aletheia.GUI` (the GUI's grouping by namespace), and generates the parser tables.
All of that is packaged as `build/core/aletheia-core.jar` and used as a plain jar
dependency, outside any source set, so IDEs only see this module's own sources.

In Eclipse, import it with *Import › Gradle › Existing Gradle Project*; the
synchronization builds the core jar. `.project` and `.classpath` are generated
by Buildship and not versioned. Eclipse has no maintained Kotlin support, so
for editing the Kotlin sources IntelliJ IDEA works better.

```sh
./gradlew test                 # tests over temporary databases (one with a writer process)
./gradlew installDist          # build/install/aletheia-webserver/
cp aletheia.webserver.properties.sample aletheia.webserver.properties   # and edit it
build/install/aletheia-webserver/bin/aletheia-webserver [aletheia.webserver.properties]
```

## Web client

The server also serves a browser client at `/` (plain HTML/CSS/JS in
`src/main/resources/web/`, no dependencies or build step) that draws the
context tree as the desktop GUI's `ContextJTree` does: the same rows (proof
mark, signature and subscription symbols, name, term, `[Context]`,
`[Assumption:n]`… and each context's `⊢ consequent [solvers]` as its last
child), the same order (dependencies first), groups shown as `→Foo` / `↳Foo`,
the light/dark theme colors (following the browser's preference) and the
DejaVu Sans Mono font, copied at build time from `Aletheia.GUI.Fonts`.

If `catalog_context` is set to a context's uuid, a second pane shows that
context's catalog as the GUI's `CatalogJTree` does: under the root catalog
node `⁂`, the namespaces of the identifiers visible from it, each with its
statement's proof mark and term; clicking an entry selects its statement in
the context tree. The panes are side by side, or one above the other on narrow
or portrait screens. As the GUI's one-touch-expandable split panes, the
divider can be dragged and has two arrows: each collapses the pane it points
to, or restores the previous position if that pane was collapsed. The browser
remembers the position and the collapsed pane, for each layout.

Clicking a reference in a term opens the tree down to that statement and
selects it, as in the GUI. Double click, the knob or `→`/`↳` expand and
collapse; the arrow keys, Home/End, PageUp/PageDown and Enter work as in a
JTree. The selected statement is kept in the URL (`#/s/<uuid>`), so it can be
bookmarked and the browser's back button works.

With a catalog context, a search box above the panes finds the statements
whose names, visible from that context, contain the text typed (ignoring
case; names starting with it first): choosing one selects it in the tree.
`/` goes to the search box. The names are read once per opening of the
database and kept in memory while it stays open.

The `ⓘ` button at the top right shows the version, as the GUI's Help/About
does (`git describe --tags --always --dirty` at build time; also
`aletheia-webserver --version`).

On phones and tablets:

- a long press (or, with a mouse, a right click) on a row with children
  *enters* it: only its subtree is shown, with the way back up as crumbs
  above it; the browser's back button leaves it again. Depth eats the width
  of small screens, and this gives it back;
- a tap on the selected row expands or collapses it (instead of a double
  tap), and the knobs have a finger-sized hit area;
- the indentation and the names' minimum width are smaller on narrow
  screens, and the divider and its arrows are bigger on touch screens;
- the page can be installed as an app ("Add to home screen"): it has a web
  app manifest and icons, and opens full screen.

## API (`/api/v1`)

| Request | Returns |
|---|---|
| `GET /roots?prefix=&offset=&limit=` | `Page<Node>`: the root contexts |
| `GET /contexts/{uuid}/children?prefix=&offset=&limit=` | `Page<Node>`: a context's statements |
| `GET /statements/{uuid}` | `StatementDetail` |
| `GET /statements/{uuid}/path` | `StatementSummary[]`, from the root context down to the statement |
| `GET /contexts/{uuid}/resolve?id=Foo.bar` | `StatementSummary` of an identifier visible from the context |
| `GET /tree/roots?prefix=&offset=&limit=` | `Page<TreeNode>`: the tree's top level, rendered |
| `GET /tree/contexts/{uuid}/children?prefix=&offset=&limit=` | `Page<TreeNode>`: a context's rows, rendered |
| `GET /tree/statements/{uuid}/path` | `TreeStep[]`: the rows to expand to reach a statement's row |
| `GET /tree/contexts/{uuid}/catalog?prefix=&offset=&limit=` | `Page<CatalogRow>`: a level of a context's catalog, rendered |
| `GET /tree/contexts/{uuid}/search?q=&limit=` | `SearchHit[]`: the statements whose visible names contain `q`, rendered |
| `GET /client` | `ClientConfig`: what the web client needs from the server (the catalog context and the version) |

Lists come ordered and grouped like the GUI's context tree: assumptions first,
then identified statements grouped by namespace, then unidentified ones. A
`Node` is either `{"type":"statement","statement":StatementSummary}` or
`{"type":"group","prefix":"Foo"}`; list a group's contents with `?prefix=Foo`.
`limit` defaults to 50 (max. 200); `hasMore` tells whether there is a next page.

The `/tree` requests serve the web client: their rows come rendered as the
GUI draws them (`aletheia.webserver.TreeRenderer`, a port of the GUI's tree
renderers), as lists of spans `{"t":text,"c":style classes,"r":referenced uuid}`.
A `TreeNode` is a `statement` row, a `group` row (with its `collapsed` and
`expanded` renderings) or a `consequent` row, which closes the last page of a
context's own level. Their order is the GUI's: each level goes through
`SorterDependencyFilter`, so statements come after those they depend on.

Null fields are omitted. Errors are `{"error":"not_found"|"bad_request"|"internal_error","message":...}`
with the matching HTTP status. The shapes are defined in
`src/main/kotlin/aletheia/webserver/Dto.kt`.
