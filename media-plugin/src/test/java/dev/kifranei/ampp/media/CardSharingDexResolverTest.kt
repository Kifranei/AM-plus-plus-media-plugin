package dev.kifranei.ampp.media

import org.junit.Assert.*
import org.junit.Test

class CardSharingDexResolverTest {
    @Test fun `uniqueOrNull refuses empty and ambiguous sets`() {
        assertNull(CardSharingDexResolver.uniqueOrNull(emptyList()))
        assertNull(CardSharingDexResolver.uniqueOrNull(listOf("a", "b")))
        assertEquals("a", CardSharingDexResolver.uniqueOrNull(listOf("a", "a")))
        assertEquals("m", CardSharingDexResolver.uniqueOrNull(listOf("m")))
    }

    @Test fun `pickProgressFieldName prefers profile name then typed progress then sole Object`() {
        class Progress
        class Other
        val progress = Progress::class.java
        val fields = listOf(
            "a" to Integer.TYPE,
            "b" to Any::class.java,
            "c" to Other::class.java,
        )
        assertEquals("b", CardSharingDexResolver.pickProgressFieldName(fields, progress, "b"))
        assertEquals(
            "owner",
            CardSharingDexResolver.pickProgressFieldName(
                listOf("a" to Integer.TYPE, "owner" to progress),
                progress,
                "missing",
            ),
        )
        assertEquals(
            "b",
            CardSharingDexResolver.pickProgressFieldName(
                listOf("a" to Integer.TYPE, "b" to Any::class.java),
                progress,
                null,
            ),
        )
        assertNull(
            CardSharingDexResolver.pickProgressFieldName(
                listOf("a" to Integer.TYPE, "b" to Any::class.java, "c" to Any::class.java),
                progress,
                null,
            ),
        )
    }

    @Test fun `isCrossClassLoader detects distinct non-null loaders`() {
        val loaderA = object : ClassLoader(null) {}
        val loaderB = object : ClassLoader(null) {}
        assertFalse(CardSharingDexResolver.isCrossClassLoader(loaderA, loaderA))
        assertTrue(CardSharingDexResolver.isCrossClassLoader(loaderA, loaderB))
        assertFalse(CardSharingDexResolver.isCrossClassLoader(null, loaderA))
        assertFalse(CardSharingDexResolver.isCrossClassLoader(loaderA, null))
    }

    @Test fun `pluginCodeJarPath handles missing resource and resolves jar file`() {
        assertNull(CardSharingDexResolver.pluginCodeJarPath(null))
        val emptyLoader = object : ClassLoader(null) {}
        assertNull(CardSharingDexResolver.pluginCodeJarPath(emptyLoader))

        val tmpJar = java.io.File.createTempFile("plugin-code-test", ".jar")
        try {
            java.util.jar.JarOutputStream(tmpJar.outputStream()).use { jar ->
                jar.putNextEntry(java.util.jar.JarEntry("classes.dex"))
                jar.write(byteArrayOf(1, 2, 3))
                jar.closeEntry()
            }
            java.net.URLClassLoader(arrayOf(tmpJar.toURI().toURL()), null).use { urlLoader ->
                assertEquals(tmpJar.canonicalPath, java.io.File(CardSharingDexResolver.pluginCodeJarPath(urlLoader)!!).canonicalPath)
            }
            val moduleFake = java.io.File.createTempFile("dev.amenhancer.module-base", ".zip")
            try {
                val pathListLoader = object : ClassLoader(null) {
                    override fun toString(): String =
                        """dalvik.system.PathClassLoader[DexPathList[[zip file "${moduleFake.absolutePath}", zip file "${tmpJar.absolutePath}"]]]"""
                }
                assertEquals(tmpJar.canonicalPath, java.io.File(CardSharingDexResolver.pluginCodeJarPath(pathListLoader)!!).canonicalPath)
            } finally {
                moduleFake.delete()
            }
        } finally {
            tmpJar.delete()
        }
    }
}
