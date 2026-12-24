package com.example.bandscope

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

class GalleryTest {
    @Test fun copiesEachPictureOnce() {
        val root = createTempDirectory().toFile()
        try {
            val dir = File(root, "20260102-030405_meteor").apply { File(this, "MSU-MR").mkdirs() }
            File(dir, "title").writeText("NOAA 1/2: APT")
            listOf("a.png", "b.png", "c.png").forEach { File(dir, "MSU-MR/$it").writeText("x") }
            val pass = SavedPass(dir)
            assertEquals("NOAA 1-2- APT 2026-01-02 03.04", pass.album)

            val copied = mutableListOf<String>()
            runCatching { copyOnce(pass) { if (it.name == "b.png") throw IOException("full") else copied += it.name } }
            copyOnce(pass) { copied += it.name } // carries on where it failed
            copyOnce(pass) { copied += it.name } // nothing left
            assertEquals(listOf("a.png", "b.png", "c.png"), copied)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun findsPassesThatNeverGotTheirPictures() {
        val root = createTempDirectory().toFile()
        try {
            val dir = File(root, "20260102-030405_meteor_m2-x_lrpt").apply { mkdirs() }
            File(dir, "title").writeText("Meteor")
            val data = File(dir, "meteor_m2-x_lrpt.cadu").apply { writeText("") }
            assertEquals(null, SavedPass(dir).unbuilt) // nothing received
            data.writeText("x")
            assertEquals(data, SavedPass(dir).unbuilt)
            File(dir, "a.png").writeText("x")
            assertEquals(null, SavedPass(dir).unbuilt)
        } finally {
            root.deleteRecursively()
        }
    }
}
