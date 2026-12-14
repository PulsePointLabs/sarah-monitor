package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Audit finding 9: a staged file left from another revision was accepted just for existing, whatever its bytes. */
class StaleStagedFileTest {
    private fun manifest(sha: String) = JSONObject().put("startMs", 1_796_000_000_000L)
        .put("files", JSONArray().put(JSONObject().put("name", "heart.csv.gz").put("sha256", sha)))

    @Test fun aFileThatDoesntMatchTheManifestIsNeverCommitted() {
        val root = Files.createTempDirectory("arch").toFile()
        val a = Archive(root)
        val id = "sess0001"
        val good = "new bytes".toByteArray()
        // Bytes from an earlier revision sitting in staging under the same name.
        File(root, "staging/$id").apply { mkdirs() }.resolve("heart.csv.gz").writeBytes("old bytes".toByteArray())
        try { a.commit(id, manifest(Archive.sha256(good))); fail("a stale file was committed") }
        catch (e: Archive.Missing) { assertTrue(e.toString(), true) }
        // The right bytes then go in.
        assertTrue(a.stage(id, "heart.csv.gz", Archive.sha256(good), good.inputStream()))
        val c = a.commit(id, manifest(Archive.sha256(good)))
        assertEquals("new bytes", File(c.folder, "heart.csv.gz").readText())
        root.deleteRecursively()
    }
}
