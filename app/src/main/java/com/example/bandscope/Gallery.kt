package com.example.bandscope

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore.Images.Media
import java.io.File
import java.io.IOException

/** Copies a picture to Pictures/Passband/[album]. */
fun saveToGallery(ctx: Context, f: File, album: String) {
    val resolver = ctx.contentResolver
    val uri = resolver.insert(Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(Media.DISPLAY_NAME, f.name)
        put(Media.MIME_TYPE, if (f.extension == "png") "image/png" else "image/jpeg")
        put(Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Passband/$album")
        put(Media.IS_PENDING, 1) // hidden until it is complete
    }) ?: throw IOException("The gallery refused ${f.name}")
    try {
        (resolver.openOutputStream(uri) ?: throw IOException("Could not write ${f.name}")).use { o -> f.inputStream().use { it.copyTo(o) } }
        resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

/** Copies the pictures of [p] that were not copied before, so one deleted from the gallery stays deleted. */
fun saveAll(ctx: Context, p: SavedPass) = copyOnce(p) { saveToGallery(ctx, it, p.album) }

internal fun copyOnce(p: SavedPass, copy: (File) -> Unit) {
    val list = File(p.dir, "in_gallery")
    val done = if (list.exists()) list.readLines().toSet() else emptySet()
    for (f in p.images) {
        val name = f.relativeTo(p.dir).path
        if (name in done) continue
        copy(f)
        list.appendText("$name\n")
    }
}
