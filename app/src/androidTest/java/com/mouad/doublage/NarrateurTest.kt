package com.mouad.doublage

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Sur un vrai Android : chaque voix se télécharge, fabrique un son et le joue jusqu'au bout. */
@RunWith(AndroidJUnit4::class)
class NarrateurTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun chaqueVoixParle() {
        val vol = Volume(ctx).apply { tonalite(5, -3); params(150) }
        val n = Narrateur(vol.session)
        for (v in VoixInternes.toutes) {
            n.charger(v, VoixInternes.telecharger(ctx, v) {})
            val t = if (v.langue == "ar") "في تلك الليلة، كانت المدينة نائمة." else "Cette nuit-là, la ville dormait."
            val s = n.fabriquer(t, 1.2f)
            assertNotNull("${v.nom} : rien", s)
            val sec = s!!.pcm.size.toFloat() / s.taux
            assertTrue("${v.nom} : durée $sec s", sec in 0.8f..6f)
            assertTrue("${v.nom} : silence", s.pcm.maxOf { kotlin.math.abs(it.toInt()) } > 2000)
            val fin = CountDownLatch(1); var ok = false
            val t0 = System.currentTimeMillis()
            n.parler(t, 1.2f, 1.2f, 0.9f, 1f) { ok = it; fin.countDown() }
            assertTrue("${v.nom} : jamais fini", fin.await(30, TimeUnit.SECONDS))
            assertTrue("${v.nom} : lecture ratée", ok)
            assertTrue("${v.nom} : coupée trop tôt", System.currentTimeMillis() - t0 > sec / 1.2f * 1000 * 0.7f)
        }
        n.liberer(); vol.liberer()
    }

    @Test fun ecranPrincipalSouvre() {
        val i = InstrumentationRegistry.getInstrumentation()
        val a = i.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(4000)
        assertEquals(false, a.isDestroyed)
        i.runOnMainSync { a.finish() }
    }
}
