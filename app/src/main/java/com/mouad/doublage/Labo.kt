package com.mouad.doublage

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Laboratoire de son : calculs purs (sans Android), testés avant chaque APK. */
object Labo {

    /** Taux d'échantillonnage de l'extrait et des essais. */
    const val TAUX = 24000

    class Son(val pcm: ShortArray, val taux: Int) {
        val dureeMs get() = pcm.size * 1000L / taux
    }

    data class Mot(val texte: String, val debut: Double, val fin: Double, val conf: Float)

    /** Une phrase de l'extrait : texte, moment, et mesures de la voix d'origine. */
    data class Phrase(val debut: Long, val fin: Long, val texte: String, val mots: Int,
                      val f0: Float = 0f, val energie: Float = 0f) {
        val debit get() = if (fin - debut > 300) mots * 1000f / (fin - debut) else 0f
    }

    /** Une voix doublée à poser dans l'extrait. */
    class Piste(val debutMs: Long, val son: Son, val gain: Float)

    // ---------- Découpage en phrases ----------

    /** Nouvelle phrase après une pause de 0,5 s, 14 mots ou 6 secondes. */
    fun phrases(mots: List<Mot>): List<Phrase> {
        val res = ArrayList<Phrase>()
        val cours = ArrayList<Mot>()
        fun finir() {
            if (cours.isEmpty()) return
            res.add(Phrase((cours.first().debut * 1000).toLong(), (cours.last().fin * 1000).toLong(),
                cours.joinToString(" ") { it.texte }, cours.size))
            cours.clear()
        }
        for (m in mots) {
            if (cours.isNotEmpty() && (m.debut - cours.last().fin >= 0.5 || cours.size >= 14 || m.fin - cours.first().debut > 6.0)) finir()
            cours.add(m)
        }
        finir()
        return res
    }

    /** Hauteur et énergie de la voix d'origine pendant une phrase. */
    fun mesurer(s: Son, p: Phrase): Phrase {
        val a = (p.debut * s.taux / 1000).toInt().coerceIn(0, s.pcm.size)
        val b = (p.fin * s.taux / 1000).toInt().coerceIn(a, s.pcm.size)
        val o = octets(s.pcm.copyOfRange(a, b))
        val hs = ArrayList<Float>(); val es = ArrayList<Float>()
        var i = 0
        while (i + 2048 <= o.size) {
            val bloc = o.copyOfRange(i, i + 2048)
            Analyse.hauteur(bloc, 2048, s.taux)?.let { hs.add(it); es.add(Analyse.energie(bloc, 2048)) }
            i += 2048
        }
        return p.copy(f0 = Analyse.mediane(hs), energie = Analyse.mediane(es))
    }

    /** Voix normale d'un personnage : milieu des valeurs connues (0 si aucune). */
    fun normale(l: List<Float>): Float = l.filter { it > 0f }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }

    // ---------- Sons ----------

    fun octets(x: ShortArray): ByteArray {
        val o = ByteArray(x.size * 2)
        for (i in x.indices) { val v = x[i].toInt(); o[2 * i] = v.toByte(); o[2 * i + 1] = (v shr 8).toByte() }
        return o
    }

    fun reechantillonner(s: Son, taux: Int): Son {
        if (s.taux == taux || s.pcm.isEmpty()) return Son(s.pcm, taux)
        val n = (s.pcm.size.toLong() * taux / s.taux).toInt()
        val pas = s.taux.toDouble() / taux
        return Son(ShortArray(n) { i ->
            val x = i * pas
            val k = x.toInt().coerceAtMost(s.pcm.size - 1)
            val k2 = min(k + 1, s.pcm.size - 1)
            (s.pcm[k] + (s.pcm[k2] - s.pcm[k]) * (x - k)).toInt().toShort()
        }, taux)
    }

    /** Lit un WAV PCM 16 bits (mono ou stéréo). null si le format est autre. */
    fun lireWav(w: ByteArray): Son? {
        if (w.size < 44 || String(w, 0, 4, Charsets.ISO_8859_1) != "RIFF") return null
        fun u(o: Int) = w[o].toInt() and 0xFF
        fun int(o: Int) = u(o) or (u(o + 1) shl 8) or (u(o + 2) shl 16) or (u(o + 3) shl 24)
        var o = 12; var taux = 0; var canaux = 1; var bits = 0
        while (o + 8 <= w.size) {
            val id = String(w, o, 4, Charsets.ISO_8859_1)
            val t = int(o + 4)
            if (id == "data") {
                if (taux <= 0 || bits != 16 || canaux !in 1..2) return null
                val dispo = w.size - o - 8
                val n = (if (t in 1..dispo) t else dispo) / (2 * canaux)
                val d = o + 8
                return Son(ShortArray(n) { i ->
                    var v = 0
                    for (c in 0 until canaux) { val p = d + 2 * (i * canaux + c); v += (u(p) or (w[p + 1].toInt() shl 8)) }
                    (v / canaux).toShort()
                }, taux)
            }
            if (t < 0) return null
            if (id == "fmt " && o + 24 <= w.size) { canaux = u(o + 10); taux = int(o + 12); bits = u(o + 22) }
            o += 8 + t + (t and 1)
        }
        return null
    }

    fun wav(s: Son): ByteArray = entete(s.pcm.size * 2, s.taux) + octets(s.pcm)

    fun entete(taille: Int, taux: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + taille).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(taux).putInt(taux * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(taille)
        return b.array()
    }

    /**
     * Mélange : l'original baisse à `fond` (0..1) pendant que les voix parlent, avec une pente de 0,1 s.
     * Deux voix ne se chevauchent jamais : la suivante attend la fin de la précédente.
     */
    fun melanger(original: Son, voix: List<Piste>, fond: Float): Son {
        val taux = original.taux
        val poses = ArrayList<Pair<Int, Piste>>()
        var libre = 0
        for (p in voix.sortedBy { it.debutMs }) {
            val d = max((p.debutMs * taux / 1000).toInt(), libre)
            poses.add(d to p)
            libre = d + p.son.pcm.size
        }
        val sortie = ShortArray(max(original.pcm.size, libre))
        val pas = 1f / (taux / 10)
        var g = 1f; var k = 0
        for (i in sortie.indices) {
            while (k < poses.size && i >= poses[k].first + poses[k].second.son.pcm.size) k++
            val pose = poses.getOrNull(k)
            // On commence à baisser 0,1 s avant la voix
            val vise = if (pose != null && i >= pose.first - taux / 10) fond else 1f
            if (abs(g - vise) <= pas) g = vise else g += if (vise > g) pas else -pas
            var v = if (i < original.pcm.size) original.pcm[i] * g else 0f
            if (pose != null && i >= pose.first) v += pose.second.son.pcm[i - pose.first] * pose.second.gain
            sortie[i] = v.toInt().coerceIn(-32768, 32767).toShort()
        }
        return Son(sortie, taux)
    }
}
