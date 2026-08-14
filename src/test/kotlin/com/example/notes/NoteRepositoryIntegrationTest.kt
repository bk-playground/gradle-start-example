package com.example.notes

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NoteRepositoryIntegrationTest {
    private lateinit var dataSource: HikariDataSource
    private lateinit var repository: NoteRepository

    @BeforeEach
    fun setUp() {
        dataSource =
            HikariDataSource(
                HikariConfig().apply {
                    jdbcUrl = postgres.jdbcUrl
                    username = postgres.username
                    password = postgres.password
                },
            )
        Flyway
            .configure()
            .dataSource(dataSource)
            .load()
            .migrate()
        dataSource.connection.use { connection -> connection.createStatement().use { it.execute("TRUNCATE notes") } }
        repository = NoteRepository(dataSource)
    }

    @AfterEach
    fun tearDown() = dataSource.close()

    @Test
    fun `persists notes and ranks matching documents using BM25`() {
        val highlyRelevant = repository.create(NoteInput("PostgreSQL BM25", "postgres postgres postgres search ranking"))
        repository.create(NoteInput("JDBC", "Connect to postgres from a Kotlin service"))
        val unrelated = repository.create(NoteInput("Shopping", "Buy tea and coffee"))

        val results = repository.search("POSTGRES")

        assertEquals(highlyRelevant.id, results.first().note.id)
        assertTrue(results.all { it.note.id != unrelated.id })
        assertTrue(results.first().score > results.last().score)
    }

    @Test
    fun `updates and deletes persisted notes`() {
        val created = repository.create(NoteInput("Draft", "First version"))

        val updated = repository.update(java.util.UUID.fromString(created.id), NoteInput("Published", "Final version"))

        assertNotNull(updated)
        assertEquals("Published", updated.title)
        assertEquals("Final version", repository.get(java.util.UUID.fromString(created.id))?.content)
        assertTrue(repository.delete(java.util.UUID.fromString(created.id)))
        assertNull(repository.get(java.util.UUID.fromString(created.id)))
        assertFalse(repository.delete(java.util.UUID.fromString(created.id)))
    }

    companion object {
        @Container
        @JvmStatic
        val postgres =
            PostgreSQLContainer<Nothing>("postgres:17-alpine").apply {
                withDatabaseName("notes")
                withUsername("notes")
                withPassword("notes")
            }
    }
}
