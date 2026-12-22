package com.mouad.doublage

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.net.URL

/** Une voix livrée avec l'app : téléchargée une fois, puis elle marche sans compte et sans Internet. */
data class VoixInterne(val id: String, val nom: String, val langue: String, val paquet: String,
                       val locuteur: Int, val tailleMo: Int) {
    /** Valeur enregistrée dans les réglages. Les voix du téléphone y sont mises par leur nom Android. */
    val cle get() = "interne:$id"
}

object VoixInternes {

    val toutes = listOf(
        VoixInterne("tom", "Tom, homme, France", "fr", "vits-piper-fr_FR-tom-medium", 0, 64),
        VoixInterne("pierre", "Pierre, homme, France", "fr", "vits-piper-fr_FR-upmc-medium", 1, 78),
        VoixInterne("jessica", "Jessica, femme, France", "fr", "vits-piper-fr_FR-upmc-medium", 0, 78),
        VoixInterne("kareem", "Kareem, homme, arabe fusha", "ar", "vits-piper-ar_JO-kareem-medium", 0, 64)
    )

    /** Réglage « voix du téléphone », celle par défaut. */
    const val TELEPHONE = "telephone"

    fun pour(langue: String) = toutes.filter { it.langue == langue }

    /** Voix interne choisie. Rien de choisi = la première de la langue. null = voix du téléphone. */
    fun choisie(cle: String?, langue: String): VoixInterne? =
        if (cle == null) pour(langue).firstOrNull() else pour(langue).firstOrNull { it.cle == cle }

    private fun dossier(ctx: Context, v: VoixInterne) = File(ctx.filesDir, "voix/${v.paquet}")

    /** Dossier de la voix, ou null s'il faut la télécharger. */
    fun prete(ctx: Context, v: VoixInterne): File? = dossier(ctx, v).takeIf { File(it, "ok").exists() }

    private val verrou = Any()

    /** À appeler hors du fil principal. Reprend où on était si la connexion coupe. */
    fun telecharger(ctx: Context, v: VoixInterne, progres: (Int) -> Unit): File = synchronized(verrou) {
        prete(ctx, v)?.let { return it }
        val d = dossier(ctx, v)
        val part = File(ctx.filesDir, "voix/${v.paquet}.part")
        part.parentFile?.mkdirs()
        Modeles.recuperer(
            URL("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/${v.paquet}.tar.bz2"), part, progres)
        d.deleteRecursively(); d.mkdirs()
        try { deballer(part, d) } catch (e: Exception) {
            part.delete(); d.deleteRecursively()
            throw e
        }
        part.delete()
        if (modele(d) == null) { d.deleteRecursively(); throw IllegalStateException("voix incomplète") }
        File(d, "ok").writeText(v.paquet)
        return d
    }

    fun modele(d: File): File? = d.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }

    /** Déballe l'archive sans son dossier de tête, et jamais en dehors du dossier voulu. */
    fun deballer(archive: File, vers: File) {
        val base = vers.canonicalPath + File.separator
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(), true)).use { t ->
            while (true) {
                val e = t.nextEntry ?: break
                val nom = e.name.removePrefix("./").substringAfter('/', "")
                if (nom.isEmpty()) continue
                val f = File(vers, nom)
                if (!f.canonicalPath.startsWith(base)) continue
                if (e.isDirectory) f.mkdirs() else if (e.isFile) {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { t.copyTo(it) }
                }
            }
        }
    }
}
