package com.mouad.doublage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaboTest {
    private fun son(n: Int, v: Int, taux: Int = 1000) = Labo.Son(ShortArray(n) { v.toShort() }, taux)

    @Test fun wavAllerRetour() {
        val s = Labo.Son(shortArrayOf(0, 1, -1, 32767, -32768, 255, -256), 24000)
        val r = Labo.lireWav(Labo.wav(s))!!
        assertArrayEquals(s.pcm, r.pcm); assertEquals(24000, r.taux)
    }
    @Test fun pasUnWav() = assertNull(Labo.lireWav(ByteArray(100)))

    @Test fun coupeApresUnePause() {
        val p = Labo.phrases(listOf(Labo.Mot("hello", 0.0, 0.4, 1f), Labo.Mot("you", 0.5, 0.8, 1f), Labo.Mot("bye", 2.0, 2.4, 1f)))
        assertEquals(listOf("hello you", "bye"), p.map { it.texte })
        assertEquals(2000L, p[1].debut)
    }
    @Test fun coupeLesPhrasesTropLongues() {
        val p = Labo.phrases((0 until 30).map { Labo.Mot("m", it * 0.2, it * 0.2 + 0.2, 1f) })
        assertTrue(p.all { it.mots <= 14 }); assertEquals(30, p.sumOf { it.mots })
    }
    @Test fun reechantillonnageGardeLaDuree() {
        assertEquals(1000L, Labo.reechantillonner(son(24000, 5, 24000), 16000).dureeMs)
        assertEquals(1000L, Labo.reechantillonner(son(22050, 5, 22050), 24000).dureeMs)
    }
    @Test fun originalBaissePuisRemonte() {
        val m = Labo.melanger(son(3000, 1000), listOf(Labo.Piste(1000, son(500, 0), 1f)), 0.2f).pcm
        assertEquals(1000, m[500].toInt()); assertEquals(200, m[1250].toInt()); assertEquals(1000, m[2500].toInt())
    }
    @Test fun lesVoixNeSeChevauchentPas() {
        val m = Labo.melanger(son(1000, 0), listOf(Labo.Piste(0, son(800, 100), 1f), Labo.Piste(500, son(800, 100), 1f)), 0f).pcm
        assertEquals(1600, m.size); assertTrue(m.all { it.toInt() == 100 })
    }
    @Test fun pasDeDebordement() =
        assertEquals(32767, Labo.melanger(son(10, 30000), listOf(Labo.Piste(0, son(10, 30000), 2f)), 1f).pcm[5].toInt())
}
