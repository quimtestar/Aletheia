package aletheia.webserver

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.UUID

private val logger = LoggerFactory.getLogger("aletheia.webserver.Api")

/** Installs the plugins, the `/api/v1` routes and the web client (static files at `/`). */
fun Application.aletheiaApi(
    persistence: PersistenceSource,
    corsOrigins: List<String> = emptyList(),
    clientConfig: ClientConfig = ClientConfig(),
) {
    /** Runs a navigation request on a worker thread, with the database open meanwhile. */
    suspend fun <T> nav(block: NavigationService.() -> T): T =
        withContext(Dispatchers.IO) { persistence.use { NavigationService(it).block() } }

    install(DefaultHeaders)
    install(CallLogging)
    install(ContentNegotiation) {
        json(Json {
            encodeDefaults = true
            explicitNulls = false
        })
    }
    if (corsOrigins.isNotEmpty()) {
        install(CORS) {
            corsOrigins.forEach { allowHost(it.substringAfter("://"), schemes = listOf(it.substringBefore("://"))) }
            allowMethod(HttpMethod.Get)
            allowHeader(HttpHeaders.ContentType)
        }
    }
    install(StatusPages) {
        exception<NotFoundException> { call, e ->
            call.respond(HttpStatusCode.NotFound, ErrorDto("not_found", e.message))
        }
        exception<BadRequestException> { call, e ->
            call.respond(HttpStatusCode.BadRequest, ErrorDto("bad_request", e.message))
        }
        exception<DatabaseUnavailableException> { call, e ->
            logger.error(e.message, e)
            call.respond(HttpStatusCode.ServiceUnavailable, ErrorDto("database_unavailable", e.message))
        }
        exception<Throwable> { call, e ->
            logger.error("Unhandled error on ${call.request.local.uri}", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorDto("internal_error", null))
        }
    }

    routing {
        staticResources("/", "web")
        route("/api/v1") {
            get("/roots") {
                val (prefix, offset, limit) = call.listParams()
                call.respond(nav { roots(prefix, offset, limit) })
            }
            get("/contexts/{uuid}/children") {
                val uuid = call.uuidParam()
                val (prefix, offset, limit) = call.listParams()
                call.respond(nav { children(uuid, prefix, offset, limit) })
            }
            get("/contexts/{uuid}/resolve") {
                val uuid = call.uuidParam()
                val id = call.request.queryParameters["id"] ?: throw BadRequestException("Missing parameter 'id'")
                call.respond(nav { resolve(uuid, id) })
            }
            get("/statements/{uuid}") {
                val uuid = call.uuidParam()
                call.respond(nav { statement(uuid) })
            }
            get("/statements/{uuid}/path") {
                val uuid = call.uuidParam()
                call.respond(nav { path(uuid) })
            }
            get("/client") {
                call.respond(clientConfig)
            }
            // The context tree rendered as the desktop GUI's ContextJTree does.
            route("/tree") {
                get("/contexts/{uuid}/catalog") {
                    val uuid = call.uuidParam()
                    val (prefix, offset, limit) = call.listParams()
                    call.respond(nav { catalog(uuid, prefix, offset, limit) })
                }
                get("/contexts/{uuid}/search") {
                    val uuid = call.uuidParam()
                    val q = call.request.queryParameters["q"] ?: throw BadRequestException("Missing parameter 'q'")
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
                    call.respond(nav { search(uuid, q, limit) })
                }
                get("/roots") {
                    val (prefix, offset, limit) = call.listParams()
                    call.respond(nav { treeRoots(prefix, offset, limit) })
                }
                get("/contexts/{uuid}/children") {
                    val uuid = call.uuidParam()
                    val (prefix, offset, limit) = call.listParams()
                    call.respond(nav { treeChildren(uuid, prefix, offset, limit) })
                }
                get("/statements/{uuid}/path") {
                    val uuid = call.uuidParam()
                    call.respond(nav { treePath(uuid) })
                }
            }
        }
    }
}

private fun ApplicationCall.uuidParam(): UUID {
    val s = parameters["uuid"]!!
    return try {
        UUID.fromString(s)
    } catch (e: IllegalArgumentException) {
        throw BadRequestException("Invalid uuid '$s'", e)
    }
}

private data class ListParams(val prefix: String?, val offset: Int, val limit: Int)

private fun ApplicationCall.listParams(): ListParams {
    val q = request.queryParameters
    fun int(name: String, default: Int) = q[name]?.let {
        it.toIntOrNull() ?: throw BadRequestException("Invalid integer for '$name': '$it'")
    } ?: default
    return ListParams(
        prefix = q["prefix"]?.ifEmpty { null },
        offset = int("offset", 0),
        limit = int("limit", NavigationService.DEFAULT_LIMIT),
    )
}
