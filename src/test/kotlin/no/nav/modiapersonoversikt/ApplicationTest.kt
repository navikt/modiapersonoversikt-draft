package no.nav.modiapersonoversikt

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.jackson.JacksonConverter
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import io.ktor.server.websocket.*
import no.nav.modiapersonoversikt.draft.*
import no.nav.modiapersonoversikt.infrastructure.exceptionHandler
import no.nav.modiapersonoversikt.utils.JacksonUtils
import no.nav.modiapersonoversikt.utils.fromJson
import no.nav.modiapersonoversikt.utils.toJson
import no.nav.personoversikt.common.ktor.utils.Security.SubjectPrincipal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.util.UUID

private const val SEARCH_PATH = "/modiapersonoversikt-draft/api/draft/search"

class ApplicationTest : WithDatabase {
    @Test
    fun `should with empty array if no drafts exists`() {
        withTestApp(connectionUrl()) {
            val response = getDrafts()
            assertEquals(response.status, 200)
            assertEquals(response.data, emptyList<DraftDTO>())
        }
    }

    @Test
    fun `should generate uid for draft`() {
        withTestApp(connectionUrl()) {
            val res = generateUid()
            assertEquals(res.status, 200)
            assertNotNull(res.data)
        }
    }

    @Test
    fun `should just return drafts exactly matching the given context by default`() {
        withTestApp(connectionUrl()) {
            saveDraft(SaveDraftDTO("This is some content 1", mapOf("externalId" to "1231")))
            val savedDraft = saveDraft(SaveDraftDTO("This is some content 2", mapOf("externalId" to "1232")))
            saveDraft(SaveDraftDTO("This is some content 3", mapOf("externalId" to "1233")))

            val noContext = getDrafts()
            assertEquals(noContext.status, 200)
            assertEquals(noContext.data, emptyList<DraftDTO>())

            val withContext = getDrafts(context = mapOf("externalId" to "1232"))
            assertEquals(withContext.status, 200)
            assertDraftDTOMatches(savedDraft.data, withContext.data)
        }
    }

    @Test
    fun `should just return drafts partially matching the given context if exact is false`() {
        withTestApp(connectionUrl()) {
            val firstSavedDraft = saveDraft(SaveDraftDTO("This is some content 1", mapOf("externalId" to "1231", "submatch" to "id1")))
            val secondSavedDraft = saveDraft(SaveDraftDTO("This is some content 2", mapOf("externalId" to "1232", "submatch" to "id1")))
            val thirdSavedDraft = saveDraft(SaveDraftDTO("This is some content 3", mapOf("externalId" to "1233", "submatch" to "id1")))
            val responses = listOf(firstSavedDraft.data, secondSavedDraft.data, thirdSavedDraft.data)

            val withExact = getDrafts(exact = true, context = mapOf("submatch" to "id1"))
            assertEquals(withExact.status, 200)
            assertEquals(withExact.data, emptyList<DraftDTO>())

            val noExact = getDrafts(exact = false, context = mapOf("submatch" to "id1"))
            assertEquals(noExact.status, 200)
            assertDraftDTOMatches(responses, noExact.data)
        }
    }

    @Test
    fun `should return all drafts if context is empty and exact is false`() {
        withTestApp(connectionUrl()) {
            val firstSavedDraft = saveDraft(SaveDraftDTO("This is some content", mapOf("externalId" to "1231")))
            val secondSavedDraft = saveDraft(SaveDraftDTO("This is some content", mapOf("externalId" to "1232")))
            val responses = listOf(firstSavedDraft.data, secondSavedDraft.data)

            val getAllNonExact = getDrafts(exact = false)
            assertEquals(getAllNonExact.status, 200)
            assertDraftDTOMatches(responses, getAllNonExact.data)
        }
    }

    @Test
    fun `should find existing drafts using body with the same matching rules as GET`() {
        withTestApp(connectionUrl()) {
            val context = mapOf("fnr" to "synthetic-person")
            val saved = saveDraft(SaveDraftDTO("draft content", context + ("caseId" to "case-1")))
            val empty = saveDraft(SaveDraftDTO("empty context draft", emptyMap()))

            suspend fun search(body: Map<String, Any>): List<DraftDTO> {
                val response = client.post(SEARCH_PATH) {
                    contentType(ContentType.Application.Json)
                    setBody(body.toJson())
                }
                assertEquals(HttpStatusCode.OK, response.status)
                assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
                return response.bodyAsText().fromJson()
            }

            assertEquals(emptyList<DraftDTO>(), search(mapOf("context" to context)))
            assertDraftDTOMatches(saved.data, search(mapOf("context" to saved.data.context, "exact" to true)))
            assertDraftDTOMatches(saved.data, search(mapOf("context" to context, "exact" to false)))
            assertDraftDTOMatches(empty.data, search(mapOf("context" to emptyMap<String, String>())))
            assertEquals(
                setOf(saved.data, empty.data),
                search(mapOf("context" to emptyMap<String, String>(), "exact" to false)).toSet()
            )
        }
    }
}

class DraftSearchRouteTest {
    @Test
    fun `should pass only body filters and authenticated owner to the lookup`() {
        withSearchRoute { calls ->
            val response = client.post("$SEARCH_PATH?fnr=ignored&exact=true") {
                basicAuth("owner-a", "test")
                contentType(ContentType.Application.Json)
                setBody("""{"context":{"fnr":"synthetic-person"},"exact":false,"owner":"owner-b"}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(emptyList<DraftDTO>(), response.bodyAsText().fromJson<List<DraftDTO>>())
            assertEquals(
                listOf(DraftIdentificator("owner-a", mapOf("fnr" to "synthetic-person")) to false),
                calls
            )
            val secondResponse = client.post(SEARCH_PATH) {
                basicAuth("owner-b", "test")
                contentType(ContentType.Application.Json)
                setBody("""{"context":{"fnr":"synthetic-person"}}""")
            }
            assertEquals(HttpStatusCode.OK, secondResponse.status)
            assertEquals(DraftIdentificator("owner-b", mapOf("fnr" to "synthetic-person")) to true, calls.last())
        }
    }

    @Test
    fun `should reject unauthenticated searches without looking up drafts`() {
        withSearchRoute { calls ->
            val response = client.post(SEARCH_PATH) {
                contentType(ContentType.Application.Json)
                setBody("""{"context":{}}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals(emptyList<Pair<DraftIdentificator, Boolean>>(), calls)
        }
    }

    @Test
    fun `should reject invalid input without echoing it or looking up drafts`() {
        withSearchRoute { calls ->
            val invalidBodies = listOf(
                null,
                """{}""",
                """{"context":null}""",
                """{"context":{"fnr":123}}""",
                """{"context":{},"exact":"false"}""",
                """{"context":{},"exact":null}""",
                """{"context":{"fnr":"private-marker"}""",
                """{"context":{}} {"extra":"private-marker"}"""
            )
            for (body in invalidBodies) {
                val response = client.post(SEARCH_PATH) {
                    basicAuth("owner-a", "test")
                    contentType(ContentType.Application.Json)
                    if (body != null) setBody(body)
                }
                assertEquals(HttpStatusCode.BadRequest, response.status)
                assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
                assertFalse(response.bodyAsText().contains("private-marker"))
            }
            assertEquals(emptyList<Pair<DraftIdentificator, Boolean>>(), calls)
        }
    }

    @Test
    fun `should return a JSON server error when lookup fails`() {
        withSearchRoute(failLookup = true) { calls ->
            val response = client.post(SEARCH_PATH) {
                basicAuth("owner-a", "test")
                contentType(ContentType.Application.Json)
                setBody("""{"context":{"fnr":"private-marker"}}""")
            }
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
            val responseBody = response.bodyAsText()
            assertEquals(
                "An internal error occurred during routing",
                responseBody.fromJson<Map<String, Any>>()["message"]
            )
            assertFalse(responseBody.contains("private-marker"))
            assertEquals(
                listOf(DraftIdentificator("owner-a", mapOf("fnr" to "private-marker")) to true),
                calls
            )
        }
    }

    private fun withSearchRoute(
        failLookup: Boolean = false,
        test: suspend ApplicationTestBuilder.(List<Pair<DraftIdentificator, Boolean>>) -> Unit
    ) = testApplication {
        val calls = mutableListOf<Pair<DraftIdentificator, Boolean>>()
        val drafts = object : DraftDAO {
            override suspend fun get(data: DraftIdentificator, exact: Boolean): List<Draft> {
                calls.add(data to exact)
                check(!failLookup) { "Draft lookup unavailable" }
                return emptyList()
            }

            override suspend fun save(data: SaveDraft): Draft = error("Unexpected save")
            override suspend fun delete(data: DraftIdentificator) = error("Unexpected delete")
            override suspend fun deleteOldDrafts() = error("Unexpected cleanup")
        }
        val uuids = object : UuidDAO {
            override suspend fun generateUid(owner: String) = error("Unexpected UUID creation")
            override suspend fun getOwner(uuid: UUID) = error("Unexpected UUID lookup")
            override suspend fun deleteExpired() = error("Unexpected cleanup")
        }
        application {
            install(Authentication) {
                basic("test") {
                    validate { credentials ->
                        if (credentials.password == "test" && credentials.name in setOf("owner-a", "owner-b")) {
                            SubjectPrincipal(JWT.create().withSubject(credentials.name).sign(Algorithm.none()))
                        } else {
                            null
                        }
                    }
                }
                basic("ws") { validate { null } }
            }
            install(ContentNegotiation) {
                register(ContentType.Application.Json, JacksonConverter(JacksonUtils.objectMapper))
            }
            install(StatusPages) { exceptionHandler() }
            install(WebSockets)
            routing {
                route("/modiapersonoversikt-draft/api") { draftRoutes(arrayOf("test"), drafts, uuids) }
            }
        }
        test(calls)
    }
}

class JsonResponse<T>(
    val status: Int,
    val data: T,
)

suspend fun ApplicationTestBuilder.generateUid(): JsonResponse<String>  {
    val response = client.get("/modiapersonoversikt-draft/api/generate-uid") {
         accept(ContentType.Application.Json)
    }

    val data =  response.bodyAsText().fromJson<String>()
    return JsonResponse(response.status.value, data)
}

suspend fun ApplicationTestBuilder.saveDraft(draft: SaveDraftDTO): JsonResponse<DraftDTO> {
    val response = client.post("/modiapersonoversikt-draft/api/draft") {
        contentType(ContentType.Application.Json)
        setBody(draft.toJson())
    }
    val data = response.bodyAsText().fromJson<DraftDTO>()

    return JsonResponse(response.status.value, data)
}

suspend fun ApplicationTestBuilder.getDrafts(exact: Boolean? = null, context: DraftContext = emptyMap()): JsonResponse<List<DraftDTO>> {
    val params = context.toMutableMap()
    if (exact != null) {
        params["exact"] = exact.toString()
    }

    val queryParams = params
        .map { entry -> "${entry.key}=${entry.value}" }
        .joinToString("&")
        .let { if (it.isNotEmpty()) "?$it" else "" }

    val response = client.get("/modiapersonoversikt-draft/api/draft$queryParams")
    val data = response.bodyAsText().fromJson<List<DraftDTO>>()

    return JsonResponse(response.status.value, data)
}
