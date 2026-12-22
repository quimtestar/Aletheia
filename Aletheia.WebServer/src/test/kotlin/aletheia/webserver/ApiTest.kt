package aletheia.webserver

import aletheia.version.VersionManager
import aletheia.model.identifier.Identifier
import aletheia.model.statement.Context
import aletheia.model.statement.RootContext
import aletheia.model.term.FunctionTerm
import aletheia.model.term.ParameterVariableTerm
import aletheia.model.term.TauTerm
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceConfiguration
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end tests over a small database built on the fly:
 *
 * ```
 * Test : <@0:Tau -> Tau>      (root context)
 *   A : Tau                   (assumption)
 *   Bar.z : A                 (context)
 *   Foo.x : A                 (context)
 *     Inner : A               (context)
 *   Foo.y : A                 (context)
 *   (unidentified) : A        (context)
 * ```
 */
class ApiTest {
    private lateinit var dbDir: File
    private lateinit var pm: BerkeleyDBPersistenceManager
    private lateinit var root: UUID
    private lateinit var fooX: UUID
    private lateinit var unidentified: UUID

    @BeforeTest
    fun setUp() {
        dbDir = createTempDirectory("aletheia-webserver-test").toFile()
        pm = BerkeleyDBPersistenceManager(BerkeleyDBPersistenceConfiguration().also {
            it.dbFile = dbDir
            it.isAllowCreate = true
            it.isReadOnly = false
        })
        pm.beginTransaction().use { tx ->
            val rootCtx = RootContext.create(pm, tx, FunctionTerm(ParameterVariableTerm(TauTerm.instance), TauTerm.instance))
            rootCtx.identify(tx, Identifier.parse("Test"))
            val a = rootCtx.assumptions(tx)[0]
            a.identify(tx, Identifier.parse("A"))
            fun sub(id: String?): Context =
                rootCtx.openSubContext(tx, a.variable).also { if (id != null) it.identify(tx, Identifier.parse(id)) }
            sub("Bar.z")
            val fooXCtx = sub("Foo.x")
            fooXCtx.openSubContext(tx, a.variable).identify(tx, Identifier.parse("Inner"))
            fooX = fooXCtx.uuid
            sub("Foo.y")
            unidentified = sub(null).uuid
            root = rootCtx.uuid
            tx.commit()
        }
    }

    @AfterTest
    fun tearDown() {
        pm.close()
        dbDir.deleteRecursively()
    }

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { aletheiaApi(FixedPersistence(pm)) }
        block()
    }

    private suspend fun ApplicationTestBuilder.getJson(url: String, expected: HttpStatusCode = HttpStatusCode.OK): JsonObject {
        val response = client.get(url)
        val body = response.bodyAsText()
        assertEquals(expected, response.status, body)
        return Json.parseToJsonElement(body).jsonObject
    }

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.content

    /** Compact description of a page: identifiers, `<unidentified>` and `[group]`. */
    private fun JsonObject.describe(): List<String> = this["items"]!!.jsonArray.map {
        val o = it.jsonObject
        when (o.str("type")) {
            "group" -> "[${o.str("prefix")}]"
            "statement" -> o["statement"]!!.jsonObject.str("identifier") ?: "<unidentified>"
            else -> error("bad node $o")
        }
    }

    @Test
    fun rootsListsTheRootContext() = api {
        val page = getJson("/api/v1/roots")
        assertEquals(listOf("Test"), page.describe())
        val st = page["items"]!!.jsonArray[0].jsonObject["statement"]!!.jsonObject
        assertEquals("RootContext", st.str("kind"))
        assertEquals(true, st["hasChildren"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun childrenAreGroupedByNamespaceLikeTheGui() = api {
        assertEquals(listOf("A", "Bar.z", "[Foo]", "<unidentified>"), getJson("/api/v1/contexts/$root/children").describe())
        assertEquals(listOf("Foo.x", "Foo.y"), getJson("/api/v1/contexts/$root/children?prefix=Foo").describe())
    }

    @Test
    fun childrenOfANestedContext() = api {
        assertEquals(listOf("Inner"), getJson("/api/v1/contexts/$fooX/children").describe())
        val inner = getJson("/api/v1/contexts/$fooX/resolve?id=Inner").str("uuid")
        assertEquals(emptyList(), getJson("/api/v1/contexts/$inner/children").describe())
    }

    @Test
    fun childrenPaginate() = api {
        val first = getJson("/api/v1/contexts/$root/children?limit=2")
        assertEquals(listOf("A", "Bar.z"), first.describe())
        assertTrue(first["hasMore"]!!.jsonPrimitive.boolean)
        val second = getJson("/api/v1/contexts/$root/children?offset=2&limit=2")
        assertEquals(listOf("[Foo]", "<unidentified>"), second.describe())
        assertEquals(false, second["hasMore"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun statementDetailOfAContext() = api {
        val d = getJson("/api/v1/statements/$fooX")
        val summary = d["summary"]!!.jsonObject
        assertEquals("Foo.x", summary.str("identifier"))
        assertEquals("Context", summary.str("kind"))
        // The term of Foo.x is the assumption A, and links to it.
        assertEquals("A", summary["term"]!!.jsonObject.str("text"))
        val refs = summary["term"]!!.jsonObject["refs"] as JsonArray
        assertEquals(listOf("A"), refs.map { it.jsonObject.str("identifier") })
        assertEquals("Test", d["context"]!!.jsonObject.str("identifier"))
        assertEquals("A", d["consequent"]!!.jsonObject.str("text"))
    }

    @Test
    fun pathGoesFromRootToStatement() = api {
        val response = client.get("/api/v1/statements/$fooX/path")
        val path = Json.parseToJsonElement(response.bodyAsText()).jsonArray.map { it.jsonObject.str("identifier") }
        assertEquals(listOf("Test", "Foo.x"), path)
    }

    @Test
    fun resolveFindsIdentifiersVisibleFromAContext() = api {
        assertEquals(fooX.toString(), getJson("/api/v1/contexts/$root/resolve?id=Foo.x").str("uuid"))
        // From inside Foo.x, the identifiers of the enclosing contexts are visible too.
        assertEquals("Assumption", getJson("/api/v1/contexts/$fooX/resolve?id=A").str("kind"))
    }

    @Test
    fun unidentifiedStatementHasNoIdentifier() = api {
        assertNull(getJson("/api/v1/statements/$unidentified")["summary"]!!.jsonObject.str("identifier"))
    }

    @Test
    fun servesTheWebClient() = api {
        for ((path, contentType) in listOf("/" to "text/html", "/app.js" to "javascript", "/style.css" to "text/css")) {
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            assertTrue(response.headers["Content-Type"]!!.contains(contentType), "$path: ${response.headers["Content-Type"]}")
        }
    }

    private suspend fun ApplicationTestBuilder.getJsonArray(url: String): JsonArray {
        val response = client.get(url)
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status, body)
        return Json.parseToJsonElement(body).jsonArray
    }

    private fun JsonArray.text() = joinToString("") { it.jsonObject.str("t")!! }

    /** The rows of a tree page as the GUI would show them (collapsed). */
    private fun JsonObject.rows(): List<String> = this["items"]!!.jsonArray.map {
        val o = it.jsonObject
        when (o.str("type")) {
            "group" -> o["collapsed"]!!.jsonArray.text()
            else -> o["spans"]!!.jsonArray.text()
        }
    }

    @Test
    fun treeRowsAreRenderedLikeTheGui() = api {
        // An unidentified statement shows its variable's hex reference instead of a name.
        val hexRef = getJson("/api/v1/statements/$unidentified")["summary"]!!.jsonObject.str("hexRef")
        assertEquals(listOf("\u2713    Test: <\u03a4 \u2192 \u03a4> [Context] [Root]"), getJson("/api/v1/tree/roots").rows())
        assertEquals(
            listOf(
                "\u2713    A: \u03a4 [Assumption:0]",
                "?    Bar.z: A [Context]",
                "    \u2192Foo",
                "?    $hexRef: A [Context]",
                "\u22a2 \u03a4 [A]",
            ),
            getJson("/api/v1/tree/contexts/$root/children").rows(),
        )
        assertEquals(listOf("?    Foo.x: A [Context]", "?    Foo.y: A [Context]"),
            getJson("/api/v1/tree/contexts/$root/children?prefix=Foo").rows())
    }

    @Test
    fun treeRowsCarryStylesAndReferences() = api {
        val items = getJson("/api/v1/tree/contexts/$root/children")["items"]!!.jsonArray.map { it.jsonObject }
        val a = getJson("/api/v1/contexts/$root/resolve?id=A").str("uuid")
        // Bar.z : A, a reference to the (proven) assumption.
        val barZ = items[1]["spans"]!!.jsonArray.map { it.jsonObject }
        assertEquals("b q", barZ[0].str("c"))
        assertEquals(listOf("Bar.z"), barZ.filter { it.str("c") == "id" }.map { it.str("t") })
        val ref = barZ.single { it["r"] != null }
        assertEquals(a, ref.str("r"))
        assertEquals("ref p", ref.str("c"))
        // The group, expanded.
        val group = items[2]
        assertEquals("Foo", group.str("prefix"))
        assertEquals("    \u21b3Foo", group["expanded"]!!.jsonArray.text())
        // The consequent closes the list; its solvers are in italics.
        assertEquals("consequent", items.last().str("type"))
        assertEquals("ref p i", items.last()["spans"]!!.jsonArray.map { it.jsonObject }.single { it["r"] != null }.str("c"))
    }

    @Test
    fun treeConsequentComesOnlyOnTheLastPage() = api {
        val first = getJson("/api/v1/tree/contexts/$root/children?limit=2")
        assertEquals(2, first["items"]!!.jsonArray.size)
        assertTrue(first["hasMore"]!!.jsonPrimitive.boolean)
        val last = getJson("/api/v1/tree/contexts/$root/children?offset=2&limit=2")
        assertEquals(listOf("group", "statement", "consequent"),
            last["items"]!!.jsonArray.map { it.jsonObject.str("type") })
    }

    @Test
    fun treePathLeadsToAStatementRow() = api {
        val inner = getJson("/api/v1/contexts/$fooX/resolve?id=Inner").str("uuid")
        val steps = getJsonArray("/api/v1/tree/statements/$inner/path").map { it.jsonObject }
        assertEquals(
            listOf("s:$root", "g:Foo", "s:$fooX", "s:$inner"),
            steps.map { st -> st.str("group")?.let { "g:$it" } ?: "s:${st.str("statement")}" },
        )
    }

    @Test
    fun termRenderingMatchesTermToString() {
        // <@0:Τ; @1:@0 → @1>: a parameter whose type is an earlier parameter.
        val p0 = ParameterVariableTerm(TauTerm.instance)
        val p1 = ParameterVariableTerm(p0)
        val term = FunctionTerm(p0, FunctionTerm(p1, p1))
        pm.beginTransaction().use { tx ->
            val rootCtx = pm.getStatement(tx, root) as RootContext
            val ctx = rootCtx.openSubContext(tx, term)
            val names = rootCtx.variableToIdentifier(tx)
            val spans = TreeRenderer(pm, tx).statement(ctx, names)
            val text = spans.joinToString("") { it.t }
            // The GUI draws Τ and → where the text form says Tau and ->.
            val expected = term.toString(names).replace("Tau", "\u03a4").replace("->", "\u2192")
            assertTrue(text.contains(": $expected ["), "'$text' should show '$expected'")
        }
    }

    private fun JsonObject.catalogRows(): List<String> =
        this["items"]!!.jsonArray.map { it.jsonObject["spans"]!!.jsonArray.text() }

    @Test
    fun catalogIsRenderedLikeTheGui() = api {
        // Namespaces of the identifiers visible from the context (its own name
        // included); names padded to 10 columns.
        val top = getJson("/api/v1/tree/contexts/$root/catalog")
        assertEquals(
            listOf("\u2713 A         : \u03a4", "  Bar       ", "  Foo       ", "\u2713 Test      : <\u03a4 \u2192 \u03a4>"),
            top.catalogRows(),
        )
        val items = top["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("A", "Bar", "Foo", "Test"), items.map { it.str("prefix") })
        assertEquals(listOf(false, true, true, false), items.map { it["hasChildren"]!!.jsonPrimitive.boolean })
        assertEquals(getJson("/api/v1/contexts/$root/resolve?id=A").str("uuid"), items[0].str("statement"))
        assertNull(items[1]["statement"])
        assertEquals(listOf("? x         : A", "? y         : A"), getJson("/api/v1/tree/contexts/$root/catalog?prefix=Foo").catalogRows())
        // References in catalog terms are coloured but not links (CatalogJTree's aren't clickable).
        val spans = getJson("/api/v1/tree/contexts/$root/catalog?prefix=Foo")["items"]!!.jsonArray[0].jsonObject["spans"]!!.jsonArray
        assertTrue(spans.all { it.jsonObject["r"] == null })
        assertEquals("p", spans.last().jsonObject.str("c"))
    }

    @Test
    fun catalogFromANestedContextSeesTheAncestorsIdentifiers() = api {
        val rows = getJson("/api/v1/tree/contexts/$fooX/catalog")["items"]!!.jsonArray.map { it.jsonObject.str("prefix") }
        assertEquals(listOf("A", "Bar", "Foo", "Inner", "Test"), rows)
    }

    @Test
    fun searchByName() = api {
        suspend fun names(q: String, limit: Int = 50) =
            getJsonArray("/api/v1/tree/contexts/$root/search?q=${q}&limit=$limit").map { it.jsonObject.str("name") }
        // Ignoring case; names starting with the query, then segments, then the rest.
        assertEquals(listOf("A", "Bar.z"), names("a"))
        assertEquals(listOf("Foo.x", "Foo.y"), names("FOO"))
        assertEquals(listOf("Foo.x"), names("x"))
        assertEquals(listOf("Foo.x"), names("foo", limit = 1))
        assertEquals(emptyList(), names("nothing"))
        assertEquals(emptyList(), names("%20"))
        // The names visible from a nested context include its ancestors'.
        assertEquals(listOf("Inner"), getJsonArray("/api/v1/tree/contexts/$fooX/search?q=inn").map { it.jsonObject.str("name") })
        // Each hit drawn as a catalog row, with the whole name.
        val hit = getJsonArray("/api/v1/tree/contexts/$root/search?q=foo.x")[0].jsonObject
        assertEquals("? Foo.x: A", hit["spans"]!!.jsonArray.joinToString("") { it.jsonObject.str("t")!! })
        assertEquals(getJson("/api/v1/contexts/$root/resolve?id=Foo.x").str("uuid"), hit.str("statement"))
    }

    @Test
    fun clientConfiguration() = testApplication {
        application { aletheiaApi(FixedPersistence(pm), clientConfig = ClientConfig(catalogContext = root.toString())) }
        val body = Json.parseToJsonElement(client.get("/api/v1/client").bodyAsText()).jsonObject
        assertEquals(root.toString(), body.str("catalogContext"))
        // The version, as the GUI's Help/About shows it.
        assertEquals(VersionManager.getVersion(), body.str("version"))
    }

    @Test
    fun servesTheGuiFontsAndLogo() = api {
        for (path in listOf("/fonts/DejaVuSansMono.ttf", "/icons/aletheia_plain.svg", "/icons/aletheia_plain_32.png"))
            assertEquals(HttpStatusCode.OK, client.get(path).status, path)
    }

    @Test
    fun errors() = api {
        assertEquals("not_found", getJson("/api/v1/statements/${UUID.randomUUID()}", HttpStatusCode.NotFound).str("error"))
        assertEquals("bad_request", getJson("/api/v1/statements/not-a-uuid", HttpStatusCode.BadRequest).str("error"))
        assertEquals("bad_request", getJson("/api/v1/roots?limit=0", HttpStatusCode.BadRequest).str("error"))
        assertEquals("bad_request", getJson("/api/v1/contexts/$root/resolve?id=1nvalid..id", HttpStatusCode.BadRequest).str("error"))
        assertEquals("not_found", getJson("/api/v1/contexts/$root/children?prefix=Nope", HttpStatusCode.NotFound).str("error"))
        // An assumption is not a context.
        val a = getJson("/api/v1/contexts/$root/resolve?id=A").str("uuid")
        assertEquals("not_found", getJson("/api/v1/contexts/$a/children", HttpStatusCode.NotFound).str("error"))
    }
}
