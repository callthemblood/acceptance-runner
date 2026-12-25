package dev.runner.run

import kotlin.test.Test
import kotlin.test.assertEquals

class EnvFileTest {
    @Test fun `reads the usual forms`() = assertEquals(
        mapOf("A" to "1", "B" to "two words", "C" to "it's # not a comment", "G" to "a \\ b", "D" to "line\nnext", "E" to "", "F" to "a#b", "URL" to "http://x/?a=b"),
        EnvFile.parse("# comment\nA=1\nexport B=two words  # why\nC=\"it's # not a comment\"\nD=\"line\\nnext\"\nG='a \\ b' # why\nE=\n\nF=a#b\nURL=http://x/?a=b\nnot a line\n"),
    )

    @Test fun `ordinary settings are not treated as secrets`() = assertEquals(
        listOf("s3cret-value", "https://user:pw12@host/", "https://hooks.example.com/services/T000/B000/abcDEF123"),
        EnvFile.secretValues(mapOf("A" to "s3cret-value", "PORT" to "8080", "DEBUG" to "true", "ENV" to "production", "HOST" to "localhost", "BASE" to "http://localhost:8080/api", "DB" to "https://user:pw12@host/", "HOOK" to "https://hooks.example.com/services/T000/B000/abcDEF123", "API" to "https://api.example.com/v1/")),
    )
}
