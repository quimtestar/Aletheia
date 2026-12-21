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

The server also serves a minimal browser client at `/` (plain HTML/CSS/JS in
`src/main/resources/web/`, no dependencies or build step): a lazily loaded
tree on the left (or on top, on narrow screens) and the selected statement's
details on the right, with the identifiers in terms linked to their statements.
The selection is kept in the URL (`#/s/<uuid>`), so it can be bookmarked and
the browser's back button works.

## API (`/api/v1`)

| Request | Returns |
|---|---|
| `GET /roots?prefix=&offset=&limit=` | `Page<Node>`: the root contexts |
| `GET /contexts/{uuid}/children?prefix=&offset=&limit=` | `Page<Node>`: a context's statements |
| `GET /statements/{uuid}` | `StatementDetail` |
| `GET /statements/{uuid}/path` | `StatementSummary[]`, from the root context down to the statement |
| `GET /contexts/{uuid}/resolve?id=Foo.bar` | `StatementSummary` of an identifier visible from the context |

Lists come ordered and grouped like the GUI's context tree: assumptions first,
then identified statements grouped by namespace, then unidentified ones. A
`Node` is either `{"type":"statement","statement":StatementSummary}` or
`{"type":"group","prefix":"Foo"}`; list a group's contents with `?prefix=Foo`.
`limit` defaults to 50 (max. 200); `hasMore` tells whether there is a next page.

Null fields are omitted. Errors are `{"error":"not_found"|"bad_request"|"internal_error","message":...}`
with the matching HTTP status. The shapes are defined in
`src/main/kotlin/aletheia/webserver/Dto.kt`.
