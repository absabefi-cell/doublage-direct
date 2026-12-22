package com.mouad.doublage

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dit les phrases avec une voix interne. Les phrases à venir sont fabriquées d'avance (preparer),
 * pour que la voix parte tout de suite au bon moment.
 */
class Narrateur(private val session: Int) {

    class Son(val pcm: ShortArray, val taux: Int)

    private var moteur: OfflineTts? = null
    private var paquetCharge = ""
    @Volatile private var voix: VoixInterne? = null
    @Volatile private var fini = false
    private val verrou = Any()
    private val urgent = AtomicInteger(0)
    private val jeton = AtomicInteger(0)
    private val lot = AtomicInteger(0)
    private val avance = Executors.newSingleThreadExecutor()
    private val lecture = Executors.newSingleThreadExecutor()
    // Dernières phrases fabriquées (les plus vieilles sont oubliées)
    private val sons = object : LinkedHashMap<String, Son>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Son>?) = size > 16
    }

    val pret get() = voix != null && !fini

    /** Charge la voix (hors du fil principal). Lance une exception si elle ne marche pas. */
    fun charger(v: VoixInterne, d: File) = synchronized(verrou) {
        if (fini) return@synchronized
        if (paquetCharge != v.paquet) {
            voix = null
            moteur?.release(); moteur = null; paquetCharge = ""
            val m = VoixInternes.modele(d) ?: throw IllegalStateException("voix incomplète")
            moteur = OfflineTts(null, OfflineTtsConfig(model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(model = m.path, tokens = File(d, "tokens.txt").path,
                    dataDir = File(d, "espeak-ng-data").path),
                numThreads = 2)))
            paquetCharge = v.paquet
        }
        voix = v
    }

    private fun cle(v: VoixInterne, t: String, vitesse: Float) = "${v.id}|${(vitesse * 100).toInt()}|$t"

    /** Le son d'une phrase : déjà prêt, ou fabriqué maintenant. */
    fun fabriquer(t: String, vitesse: Float): Son? {
        val v = voix ?: return null
        val k = cle(v, t, vitesse)
        synchronized(sons) { sons[k] }?.let { return it }
        return synchronized(verrou) {
            synchronized(sons) { sons[k] }?.let { return@synchronized it }
            if (fini || voix != v) return@synchronized null
            val g = moteur?.generate(t, v.locuteur, vitesse) ?: return@synchronized null
            if (g.samples.isEmpty()) return@synchronized null
            val s = Son(ShortArray(g.samples.size) { (g.samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }, g.sampleRate)
            synchronized(sons) { sons[k] = s }
            s
        }
    }

    /** Fabrique d'avance les prochaines phrases. La phrase à dire maintenant passe toujours devant. */
    fun preparer(textes: List<String>, vitesse: Float) {
        if (!pret || fini) return
        val n = lot.incrementAndGet()
        avance.execute {
            for (t in textes) {
                while (urgent.get() > 0 && !fini) Thread.sleep(20)
                if (fini || n != lot.get()) return@execute
                try { fabriquer(t, vitesse) } catch (_: Exception) {}
            }
        }
    }

    /**
     * Dit la phrase. acceleration = rattrapage du retard, hauteur = voix plus grave ou plus aiguë.
     * fin(true) quand elle est dite, fin(false) si elle n'a pas pu l'être.
     */
    fun parler(t: String, vitesse: Float, acceleration: Float, hauteur: Float, volume: Float, fin: (Boolean) -> Unit) {
        val j = jeton.incrementAndGet()
        lecture.execute {
            urgent.incrementAndGet()
            val s = try { if (j == jeton.get()) fabriquer(t, vitesse) else null } catch (_: Exception) { null }
                finally { urgent.decrementAndGet() }
            if (j != jeton.get()) return@execute
            val ok = s != null && try { jouer(s, acceleration, hauteur, volume, j) } catch (_: Exception) { false }
            if (j == jeton.get()) fin(ok)
        }
    }

    private fun jouer(s: Son, vitesse: Float, hauteur: Float, volume: Float, j: Int): Boolean {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(s.taux).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val min = AudioTrack.getMinBufferSize(s.taux, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val piste = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format).setSessionId(session)
            .setBufferSizeInBytes(maxOf(min, s.taux / 2) * 2).build()
        try {
            piste.setVolume(volume)
            if (vitesse != 1f || hauteur != 1f)
                piste.playbackParams = PlaybackParams().setSpeed(vitesse).setPitch(hauteur)
            piste.play()
            val debut = System.currentTimeMillis()
            var i = 0
            while (i < s.pcm.size) {
                if (fini || j != jeton.get()) return false
                val n = piste.write(s.pcm, i, minOf(2048, s.pcm.size - i))
                if (n <= 0) return false
                i += n
            }
            piste.stop()   // joue ce qui reste dans le tampon
            // Phrase courte : tout est déjà dans le tampon alors que le son n'a pas commencé (position 0).
            // On attend donc la fin réelle, ou au plus la durée prévue et une marge.
            val limite = debut + (s.pcm.size * 1000L / s.taux / vitesse).toLong() + 800
            var commence = false
            while (System.currentTimeMillis() < limite) {
                if (fini || j != jeton.get()) return false
                val p = piste.playbackHeadPosition
                if (p >= s.pcm.size || (commence && p == 0)) break
                if (p > 0) commence = true
                Thread.sleep(15)
            }
            return true
        } finally {
            try { piste.pause(); piste.flush() } catch (_: Exception) {}
            piste.release()
        }
    }

    /** Se tait tout de suite (pause, saut dans la vidéo). */
    fun taire() { jeton.incrementAndGet(); lot.incrementAndGet() }

    fun liberer() {
        fini = true
        taire()
        avance.shutdown(); lecture.shutdown()
        // Le moteur finit peut-être une phrase : on le ferme après, sans bloquer l'écran
        Thread { synchronized(verrou) { voix = null; moteur?.release(); moteur = null } }.start()
    }
}
