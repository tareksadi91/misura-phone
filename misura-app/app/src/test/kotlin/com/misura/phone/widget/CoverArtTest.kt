package com.misura.phone.widget

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.misura.phone.store.StorageCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** Round 3: a cut-out cover (transparent margins) is kept trimmed to its picture with its transparency; covers are a bounded cache. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CoverArtTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })

    /** 100×100, transparent, with an opaque 40×60 block whose corners are transparent (a cut-out shape). */
    private fun cutOut(): Bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.TRANSPARENT)
        for (x in 30 until 70) for (y in 20 until 80) setPixel(x, y, Color.rgb(200, 120, 40))
        setPixel(30, 20, Color.TRANSPARENT)
    }

    @Test fun transparentMarginsAreTrimmedSoTheCoverFillsTheTile() {
        val art = CoverArt(ctx, cipher)
        art.keep("com.example.audio", cutOut())
        val b = art.load("com.example.audio")!!
        assertEquals(40, b.width); assertEquals(60, b.height)
    }

    @Test fun transparencyInsideIsKeptNotBlack() {
        val art = CoverArt(ctx, cipher)
        art.keep("com.example.audio2", cutOut())
        val b = art.load("com.example.audio2")!!
        assertTrue("corner alpha ${Color.alpha(b.getPixel(0, 0))}", Color.alpha(b.getPixel(0, 0)) < 128)
    }

    @Test fun coversAreABoundedCacheOldestFirst() {
        val art = CoverArt(ctx, cipher)
        val pkgs = (1..25).map { "com.example.app$it" }
        pkgs.forEachIndexed { i, p ->
            art.keep(p, Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(i * 10, 0, 0)) })
            art.file(p).setLastModified(1_000_000L + i * 1000L)
        }
        art.keep("com.example.last", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) })
        assertEquals(null, art.load("com.example.app1"))
        assertTrue(art.load("com.example.last") != null)
        assertTrue((java.io.File(ctx.filesDir, "widget-art").listFiles()?.size ?: 0) <= 20)
    }

    @Test fun aKeptWidgetsCoverStaysWhateverItsAge() {
        val art = CoverArt(ctx, cipher, keepAlways = { setOf("com.example.mine") })
        art.keep("com.example.mine", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) })
        art.file("com.example.mine").setLastModified(1L)
        (1..25).forEach { art.keep("com.example.other$it", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(it * 9, 1, 1)) }) }
        assertTrue(art.load("com.example.mine") != null)
    }
}
