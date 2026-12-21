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
fun Application.aletheiaApi(service: NavigationService, corsOrigins: List<String> = emptyList()) {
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
                call.respond(io { service.roots(prefix, offset, limit) })
            }
            get("/contexts/{uuid}/children") {
                val uuid = call.uuidParam()
                val (prefix, offset, limit) = call.listParams()
                call.respond(io { service.children(uuid, prefix, offset, limit) })
            }
            get("/contexts/{uuid}/resolve") {
                val uuid = call.uuidParam()
                val id = call.request.queryParameters["id"] ?: throw BadRequestException("Missing parameter 'id'")
                call.respond(io { service.resolve(uuid, id) })
            }
            get("/statements/{uuid}") {
                val uuid = call.uuidParam()
                call.respond(io { service.statement(uuid) })
            }
            get("/statements/{uuid}/path") {
                val uuid = call.uuidParam()
                call.respond(io { service.path(uuid) })
            }
            // The context tree rendered as the desktop GUI's ContextJTree does.
            route("/tree") {
                get("/roots") {
                    val (prefix, offset, limit) = call.listParams()
                    call.respond(io { service.treeRoots(prefix, offset, limit) })
                }
                get("/contexts/{uuid}/children") {
                    val uuid = call.uuidParam()
                    val (prefix, offset, limit) = call.listParams()
                    call.respond(io { service.treeChildren(uuid, prefix, offset, limit) })
                }
                get("/statements/{uuid}/path") {
                    val uuid = call.uuidParam()
                    call.respond(io { service.treePath(uuid) })
                }
            }
        }
    }
}

/** The service blocks on BerkeleyDB: keep it off the request threads. */
private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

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
