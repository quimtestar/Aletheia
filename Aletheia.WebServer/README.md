# Aletheia.WebServer

Stand-alone, read-only JSON API to navigate the Aletheia context tree from a
web or mobile client. It opens its own BerkeleyDB database (BerkeleyDB JE allows
a single writer process per environment) and serves `/api/v1` with Ktor.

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
./gradlew test                 # integration tests over a temporary database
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

Clicking a reference in a term opens the tree down to that statement and
selects it, as in the GUI. Double click, the knob or `→`/`↳` expand and
collapse; the arrow keys, Home/End, PageUp/PageDown and Enter work as in a
JTree. The selected statement is kept in the URL (`#/s/<uuid>`), so it can be
bookmarked and the browser's back button works.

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
