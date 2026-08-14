package com.example.notes

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import org.flywaydb.core.Flyway
import java.time.OffsetDateTime
import java.util.UUID

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port, host = "0.0.0.0", module = Application::module).start(wait = true)
}

fun Application.module(repository: NoteRepository = NoteRepository(Database.dataSource())) {
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<IllegalArgumentException> { call, error ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse(error.message ?: "Invalid request"))
        }
    }

    routing {
        get("/health") { call.respond(mapOf("status" to "ok")) }
        route("/notes") {
            get {
                val limit =
                    call.request.queryParameters["limit"]
                        ?.toIntOrNull()
                        ?.coerceIn(1, 100) ?: 50
                call.respond(repository.list(limit))
            }
            get("/search") {
                val query = call.request.queryParameters["q"] ?: throw IllegalArgumentException("Missing q")
                call.respond(repository.search(query))
            }
            get("/{id}") {
                val note =
                    repository.get(call.noteId()) ?: run {
                        call.respond(HttpStatusCode.NotFound, ErrorResponse("Note not found"))
                        return@get
                    }
                call.respond(note)
            }
            post {
                val body = call.receive<NoteInput>().validated()
                val note = repository.create(body)
                call.respond(HttpStatusCode.Created, note)
            }
            put("/{id}") {
                val note =
                    repository.update(call.noteId(), call.receive<NoteInput>().validated()) ?: run {
                        call.respond(HttpStatusCode.NotFound, ErrorResponse("Note not found"))
                        return@put
                    }
                call.respond(note)
            }
            delete("/{id}") {
                if (repository.delete(call.noteId())) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.respond(HttpStatusCode.NotFound, ErrorResponse("Note not found"))
                }
            }
        }
    }
}

private fun io.ktor.server.application.ApplicationCall.noteId(): UUID =
    parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw IllegalArgumentException("id must be a UUID")

@Serializable data class NoteInput(
    val title: String,
    val content: String,
)

@Serializable data class Note(
    val id: String,
    val title: String,
    val content: String,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable data class SearchResult(
    val note: Note,
    val score: Double,
)

@Serializable data class ErrorResponse(
    val error: String,
)

private fun NoteInput.validated(): NoteInput {
    require(title.isNotBlank()) { "title cannot be blank" }
    require(title.length <= 200) { "title must be at most 200 characters" }
    require(content.isNotBlank()) { "content cannot be blank" }
    return copy(title = title.trim(), content = content.trim())
}

object Database {
    fun dataSource(): HikariDataSource {
        val config =
            HikariConfig().apply {
                jdbcUrl = System.getenv("DATABASE_URL") ?: "jdbc:postgresql://localhost:5432/notes"
                username = System.getenv("DATABASE_USER") ?: "notes"
                password = System.getenv("DATABASE_PASSWORD") ?: "notes"
                maximumPoolSize = 10
            }
        return HikariDataSource(config).also {
            Flyway
                .configure()
                .dataSource(it)
                .load()
                .migrate()
        }
    }
}

class NoteRepository(
    private val dataSource: HikariDataSource,
) {
    fun list(limit: Int): List<Note> =
        dataSource.connection.use { connection ->
            connection.prepareStatement("SELECT * FROM notes ORDER BY updated_at DESC LIMIT ?").use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { rows -> rows.asNotes() }
            }
        }

    fun get(id: UUID): Note? =
        dataSource.connection.use { connection ->
            connection.prepareStatement("SELECT * FROM notes WHERE id = ?").use { statement ->
                statement.setObject(1, id)
                statement.executeQuery().use { rows -> if (rows.next()) rows.toNote() else null }
            }
        }

    fun create(input: NoteInput): Note {
        val id = UUID.randomUUID()
        return dataSource.connection.use { connection ->
            connection.prepareStatement("INSERT INTO notes (id, title, content) VALUES (?, ?, ?) RETURNING *").use { statement ->
                statement.setObject(1, id)
                statement.setString(2, input.title)
                statement.setString(3, input.content)
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.toNote()
                }
            }
        }
    }

    fun update(
        id: UUID,
        input: NoteInput,
    ): Note? =
        dataSource.connection.use { connection ->
            connection.prepareStatement(UPDATE_NOTE_SQL).use { statement ->
                statement.setString(1, input.title)
                statement.setString(2, input.content)
                statement.setObject(3, id)
                statement.executeQuery().use { rows -> if (rows.next()) rows.toNote() else null }
            }
        }

    fun delete(id: UUID): Boolean =
        dataSource.connection.use { connection ->
            connection.prepareStatement("DELETE FROM notes WHERE id = ?").use { statement ->
                statement.setObject(1, id)
                statement.executeUpdate() ==
                    1
            }
        }

    /** BM25 over title + content. Statistics are calculated from the PostgreSQL corpus at query time. */
    fun search(query: String): List<SearchResult> {
        val terms = Tokenizer.terms(query)
        if (terms.isEmpty()) return emptyList()
        return dataSource.connection.use { connection ->
            connection.prepareStatement(BM25_SQL).use { statement ->
                statement.setArray(1, connection.createArrayOf("text", terms.toTypedArray()))
                statement.executeQuery().use { rows ->
                    buildList { while (rows.next()) add(SearchResult(rows.toNote(), rows.getDouble("score"))) }
                }
            }
        }
    }

    private fun java.sql.ResultSet.asNotes(): List<Note> = buildList { while (next()) add(toNote()) }

    private fun java.sql.ResultSet.toNote() =
        Note(
            id = getObject("id", UUID::class.java).toString(),
            title = getString("title"),
            content = getString("content"),
            createdAt = getObject("created_at", OffsetDateTime::class.java).toString(),
            updatedAt = getObject("updated_at", OffsetDateTime::class.java).toString(),
        )

    private companion object {
        const val UPDATE_NOTE_SQL =
            "UPDATE notes SET title = ?, content = ?, updated_at = now() WHERE id = ? RETURNING *"

        // k1=1.2 and b=0.75 are standard BM25 parameters.
        val BM25_SQL =
            """
            WITH query_terms AS (SELECT DISTINCT unnest(?::text[]) AS term),
            tokens AS (SELECT n.id, regexp_split_to_table(lower(n.title || ' ' || n.content), '[^[:alnum:]]+') AS term FROM notes n),
            doc_lengths AS (SELECT id, count(*)::float AS length FROM tokens WHERE term <> '' GROUP BY id),
            corpus AS (SELECT count(*)::float AS documents, coalesce(avg(length), 0)::float AS average_length FROM doc_lengths),
            term_frequencies AS (SELECT id, term, count(*)::float AS frequency FROM tokens WHERE term <> '' GROUP BY id, term),
            document_frequencies AS (SELECT term, count(*)::float AS frequency FROM term_frequencies GROUP BY term)
            SELECT n.*, sum(ln(1 + (c.documents - df.frequency + 0.5) / (df.frequency + 0.5)) *
                ((tf.frequency * 2.2) / (tf.frequency + 1.2 * (1 - 0.75 + 0.75 * dl.length / nullif(c.average_length, 0))))) AS score
            FROM query_terms q JOIN term_frequencies tf ON tf.term = q.term JOIN document_frequencies df ON df.term = q.term
            JOIN doc_lengths dl ON dl.id = tf.id JOIN notes n ON n.id = tf.id CROSS JOIN corpus c
            GROUP BY n.id, n.title, n.content, n.created_at, n.updated_at ORDER BY score DESC, n.updated_at DESC LIMIT 50
            """.trimIndent()
    }
}

object Tokenizer {
    fun terms(value: String): List<String> =
        value
            .lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
            .distinct()
            .take(20)
}
