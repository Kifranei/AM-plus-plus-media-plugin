package dev.kifranei.ampp.media

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * [OFF] is the default: nothing is hooked and Apple Music is untouched.
 * [COVER] derives accent colours from the currently playing song's cover artwork and recolours
 * controls/accents only (native page backgrounds, Player, and Lyrics remain untouched).
 * [SYSTEM] reads Android 12+ system dynamic wallpaper colours (`system_accent1_*` / `system_neutral*`)
 * and applies them globally to accents, page backgrounds, and surfaces in both Light and Dark modes
 * while strictly preserving native Player and Lyrics colours.
 * A change takes effect after Apple Music restarts.
 */
internal enum class MonetMode(val storage: String) {
    OFF("off"),
    COVER("app"),
    SYSTEM("system");

    val affectsPlayer get() = false
    val affectsApp get() = this != OFF
    val affectsSurfaces get() = this == SYSTEM
    val usesCover get() = this == COVER
    val isEnabled get() = this != OFF

    companion object {
        fun decode(raw: String?): MonetMode = when (raw?.trim()?.lowercase()) {
            "app", "cover" -> COVER
            "system" -> SYSTEM
            else -> OFF
        }
    }
}

/** Last derived seed, persisted so the very first inflate after a cold start already has the colour. */
internal class SeedStore(private val directory: File) {
    private val file get() = File(directory, "last-seed.txt")
    fun read(): Int? = runCatching { if (file.isFile) file.readText().trim().toLong(16).toInt() else null }.getOrNull()

    @Synchronized
    fun write(seed: Int) = runCatching { atomicWrite(directory, "last-seed.txt", Integer.toHexString(seed)) }.let { }
}

internal fun atomicWrite(directory: File, name: String, text: String) {
    check(directory.isDirectory || directory.mkdirs())
    val target = File(directory, name)
    val temporary = File(directory, "$name.tmp")
    try {
        temporary.outputStream().use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        try {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        temporary.delete()
    }
}
