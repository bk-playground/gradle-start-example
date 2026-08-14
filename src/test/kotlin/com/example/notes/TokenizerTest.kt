package com.example.notes

import kotlin.test.Test
import kotlin.test.assertEquals

class TokenizerTest {
    @Test fun `normalizes and deduplicates search terms`() {
        assertEquals(listOf("postgres", "bm25", "notes"), Tokenizer.terms("Postgres, BM25! postgres notes"))
    }
}
