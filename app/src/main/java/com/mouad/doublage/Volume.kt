package com.mouad.doublage

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.speech.tts.TextToSpeech

/** Volume de la voix traduite : de 20 % à 300 % (au-delà de 100 %, amplification). */
class Volume(context: Context) {
    val session = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
    private val ampli: LoudnessEnhancer? = try {
        LoudnessEnhancer(session).apply { enabled = true }
    } catch (e: Exception) { null }

    private val egaliseur: Equalizer? = try {
        Equalizer(0, session).apply { enabled = true }
    } catch (e: Exception) { null }

    /** Graves et aigus de la voix, en décibels (0 = son normal). */
    fun tonalite(graves: Int, aigus: Int) {
        val e = egaliseur ?: return
        try {
            val (lo, hi) = e.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
            for (b in 0 until e.numberOfBands) {
                val hz = e.getCenterFreq(b.toShort()) / 1000
                e.setBandLevel(b.toShort(), Analyse.niveauBande(hz, graves, aigus).coerceIn(lo, hi).toShort())
            }
        } catch (_: Exception) {}
    }

    /** L'amplification marche : on peut baisser YouTube sans rendre la traduction trop faible. */
    val amplificationOk get() = ampli != null

    /** Paramètres à passer à tts.speak() pour un volume en pourcentage. */
    fun params(pourcent: Int, compensationMb: Int = 0): Bundle {
        try { ampli?.setTargetGain(Analyse.gainMb(pourcent) + compensationMb) } catch (_: Exception) {}
        return Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Analyse.volumeTts(pourcent))
        }
    }

    fun liberer() {
        try { ampli?.release() } catch (_: Exception) {}
        try { egaliseur?.release() } catch (_: Exception) {}
    }
}
