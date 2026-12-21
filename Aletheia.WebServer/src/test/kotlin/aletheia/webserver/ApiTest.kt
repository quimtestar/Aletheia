package aletheia.webserver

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
        application { aletheiaApi(NavigationService(pm)) }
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
