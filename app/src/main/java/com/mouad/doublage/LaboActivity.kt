package com.mouad.doublage

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Laboratoire de son : un court extrait, plusieurs doublages, on écoute, on note, on garde le meilleur. */
class LaboActivity : ComponentActivity() {

    /** Les réglages d'un essai. */
    private data class Recette(val nom: String, val cible: String, val homme: String, val femme: String,
                               val vitesse: Float, val hauteur: Float, val emotions: Int, val fond: Int)

    private val prefs by lazy { getSharedPreferences(DoublageService.PREFS, MODE_PRIVATE) }
    private val dossier by lazy { File(filesDir, "labo").apply { mkdirs() } }
    private lateinit var etat: TextView
    private lateinit var texte: TextView
    private lateinit var spSource: Spinner
    private lateinit var spCible: Spinner
    private lateinit var spAccent: Spinner
    private lateinit var spHomme: Spinner
    private lateinit var spFemme: Spinner
    private lateinit var spPhrase: Spinner
    private lateinit var phraseLibre: EditText
    private lateinit var listeEssais: LinearLayout
    private var tts: TextToSpeech? = null
    private var lecteur: MediaPlayer? = null
    private var secondes = 60
    private var brave = false
    @Volatile private var occupe = false
    @Volatile private var ferme = false
    private var phrases: List<Labo.Phrase> = emptyList()
    private var trads: List<String> = emptyList()
    private var cibleTrads = ""
    private var accents: List<Locale> = emptyList()
    private var voixH: List<Voice> = emptyList()
    private var voixF: List<Voice> = emptyList()
    private val attentes = ConcurrentHashMap<String, Pair<CountDownLatch, BooleanArray>>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun cible() = prefs.getString("labo_cible", null) ?: prefs.getString("cible", "fr") ?: "fr"
    private fun source() = (prefs.getString("labo_source", null) ?: prefs.getString("source", "en") ?: "en")
        .let { if (it == Langues.AUTO) "en" else it }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.RECORD_AUDIO] == true)
            capture.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        else dire("Permission micro refusée : Android l'exige pour capter le son de la vidéo.")
    }

    private val capture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != RESULT_OK || r.data == null) { dire("Capture refusée."); return@registerForActivityResult }
        startForegroundService(Intent(this, LaboService::class.java)
            .putExtra("code", r.resultCode).putExtra("data", r.data).putExtra("secondes", secondes))
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com"))
        try { startActivity(if (brave) Intent(i).setPackage("com.brave.browser") else i) }
        catch (_: Exception) { dire("Ouvre YouTube et lance ta vidéo.") }
    }

    // ---------- Écran ----------

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(40)) }
        fun txt(t: String, taille: Float = 14f) = TextView(this).apply { text = t; textSize = taille; setPadding(0, dp(6), 0, 0); col.addView(this) }
        fun titre(t: String) = txt(t, 18f).apply { setTypeface(null, Typeface.BOLD); setPadding(0, dp(22), 0, dp(4)) }
        fun bouton(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() }; col.addView(this) }
        fun liste() = Spinner(this).also { col.addView(it) }

        txt("Laboratoire de son", 26f).apply { setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#1B7F4B")) }
        txt("Un court extrait, plusieurs doublages : écoute, note, garde le meilleur.")
        etat = txt("", 15f).apply { setTypeface(null, Typeface.BOLD_ITALIC) }

        titre("1. Enregistrer le son d'une vidéo")
        val durees = listOf(60, 120, 180)
        liste().apply { remplir(this, durees.map { "${it / 60} minute" + if (it > 60) "s" else "" }, 0) { secondes = durees[it] } }
        col.addView(CheckBox(this).apply { text = "Ouvrir YouTube dans Brave"; setOnCheckedChangeListener { _, v -> brave = v } })
        bouton("Enregistrer (ouvre YouTube)") {
            when {
                DoublageService.enMarche -> dire("Arrête d'abord le doublage en direct.")
                LaboService.enMarche -> dire("Enregistrement déjà en cours.")
                occupe -> dire("Attends la fin du travail en cours.")
                else -> { stopper(); permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) }
            }
        }
        bouton("Arrêter l'enregistrement") {
            if (LaboService.enMarche) startService(Intent(this, LaboService::class.java).setAction("STOP"))
        }
        bouton("Écouter l'extrait original") { jouer(LaboService.fichier(this)) }

        titre("2. Comprendre et traduire")
        txt("Langue de la vidéo")
        spSource = liste()
        remplir(spSource, Langues.sources.map { Langues.etiquetteSource(it) }, Langues.sources.indexOfFirst { it.code == source() }) {
            prefs.edit().putString("labo_source", Langues.sources[it].code).apply()
        }
        txt("Langue du doublage")
        spCible = liste()
        remplir(spCible, Langues.toutes.map { it.nom }, Langues.toutes.indexOfFirst { it.code == cible() }) {
            prefs.edit().putString("labo_cible", Langues.toutes[it].code).apply()
            majAccents()
        }
        bouton("Analyser l'extrait") { travail { analyser() } }
        texte = txt("")

        titre("3. Choisir la voix")
        txt("Accent (seulement ceux installés sur ce téléphone)")
        spAccent = liste()
        txt("Voix homme"); spHomme = liste()
        txt("Voix femme"); spFemme = liste()
        bouton("Ajouter d'autres voix") {
            try { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
            catch (_: Exception) { dire("Va dans Paramètres > Synthèse vocale.") }
        }
        curseur(col, "Vitesse", "labo_vitesse", 60, 200, 110) { "x%.2f".format(it / 100f) }
        curseur(col, "Hauteur", "labo_hauteur", 60, 160, 100) { "x%.2f".format(it / 100f) }
        curseur(col, "Force des émotions", "labo_emotions", 0, 100, 60) { "$it %" }
        curseur(col, "Son original pendant la voix", "labo_fond", 0, 100, 25) { "$it %" }

        titre("4. Créer les essais")
        bouton("Essai avec mes réglages") { recette()?.let { r -> lancer { listOf(r) } } }
        bouton("Comparer 4 styles") {
            recette()?.let { r -> lancer { listOf(
                r.copy(nom = "${r.nom} · Neutre", emotions = 0, vitesse = 1.1f, hauteur = 1f),
                r.copy(nom = "${r.nom} · Émotion forte", emotions = 100, vitesse = 1.1f, hauteur = 1f),
                r.copy(nom = "${r.nom} · Joyeux et vif", emotions = 100, vitesse = 1.25f, hauteur = 1.12f),
                r.copy(nom = "${r.nom} · Grave et calme", emotions = 50, vitesse = 1f, hauteur = 0.88f)) } }
        }
        bouton("Comparer tous les accents") {
            recette()?.let { r ->
                val l = accents
                lancer { l.map { a -> val (h, f) = trier(voixDe(a)); r.copy(nom = nomAccent(a), homme = h.first().name, femme = f.first().name) } }
            }
        }

        titre("5. Écouter et noter")
        listeEssais = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listeEssais)
        bouton("Partager mes notes") {
            val l = essais().joinToString("\n") { e -> "${e.optInt("note")}/10 : ${e.optString("nom")} (vitesse ${e.optDouble("vitesse")}, " +
                "hauteur ${e.optDouble("hauteur")}, émotions ${e.optInt("emotions")} %, voix ${e.optString("homme")} / ${e.optString("femme")})" }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, l.ifBlank { "Aucun essai" }), "Mes notes"))
        }

        titre("6. Voix avec vraie émotion (Gemini, facultatif)")
        txt("Une phrase à la fois. Il faut ta clé Gemini (aistudio.google.com). La phrase est envoyée à Google, et des limites ou des frais peuvent s'appliquer selon ton compte.", 12f)
        val cle = EditText(this).apply {
            hint = "Clé Gemini"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("gemini_cle", ""))
        }
        col.addView(cle)
        spPhrase = liste()
        phraseLibre = EditText(this).apply { hint = "Phrase à dire (tu peux la changer, même en darija)" }
        col.addView(phraseLibre)
        val emotions = listOf("Joie" to "joyful, laughing, full of energy", "Colère" to "angry, loud and tense",
            "Tristesse" to "sad, voice breaking, close to tears", "Peur" to "frightened, breathless, whispering",
            "Humour" to "playful, teasing, comic timing", "Neutre" to "")
        var emotion = 0
        liste().apply { remplir(this, emotions.map { it.first }, 0) { emotion = it } }
        val vg = listOf("Homme (Puck)" to "Puck", "Homme (Charon)" to "Charon", "Femme (Kore)" to "Kore", "Femme (Leda)" to "Leda")
        var voixG = 0
        liste().apply { remplir(this, vg.map { it.first }, 0) { voixG = it } }
        bouton("Écouter avec Gemini") {
            val k = cle.text.toString().trim(); val t = phraseLibre.text.toString().trim()
            prefs.edit().putString("gemini_cle", k).apply()
            if (k.isEmpty() || t.isEmpty()) dire("Il faut une clé et une phrase.")
            else travail {
                dire("Gemini prépare la voix...")
                val f = File(dossier, "gemini.wav")
                f.writeBytes(Gemini.parler(k, t, emotions[emotion].second, vg[voixG].second))
                dire("Voix Gemini : ${emotions[emotion].first}")
                runOnUiThread { jouer(f) }
            }
        }
        bouton("Même phrase avec la voix Android") {
            val t = phraseLibre.text.toString().trim(); val r = recette()
            if (t.isEmpty()) dire("Écris une phrase.")
            else if (r != null) travail {
                val f = File(dossier, "android.wav")
                if (!synthese(t, if (voixG < 2) r.homme else r.femme, r.vitesse, r.hauteur, f)) throw IllegalStateException("la voix n'a pas répondu")
                runOnUiThread { jouer(f) }
            }
        }

        setContentView(ScrollView(this).apply { addView(col) })
        charger()
        afficherEssais()
        tts = TextToSpeech(this) { s ->
            if (s != TextToSpeech.SUCCESS) { dire("Synthèse vocale indisponible."); return@TextToSpeech }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) = fini(id, true)
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = fini(id, false)
                override fun onError(id: String?, code: Int) = fini(id, false)
                override fun onStop(id: String?, i: Boolean) = fini(id, false)
            })
            runOnUiThread { majAccents() }
        }
    }

    private fun remplir(sp: Spinner, noms: List<String>, choisi: Int, f: (Int) -> Unit) {
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, noms)
        sp.setSelection(choisi.coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = f(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun curseur(col: LinearLayout, nom: String, cle: String, lo: Int, hi: Int, defaut: Int, f: (Int) -> String) {
        val t = TextView(this).apply { setPadding(0, dp(8), 0, 0) }
        val v = prefs.getInt(cle, defaut)
        t.text = "$nom : ${f(v)}"
        col.addView(t)
        col.addView(barre(hi - lo, v - lo) { t.text = "$nom : ${f(it + lo)}"; prefs.edit().putInt(cle, it + lo).apply() })
    }

    private fun barre(maxi: Int, valeur: Int, f: (Int) -> Unit) = SeekBar(this).apply {
        max = maxi; progress = valeur
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = f(p)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    private fun dire(t: String) = runOnUiThread { etat.text = t }

    /** Un seul travail à la fois, hors du fil principal. */
    private fun travail(f: () -> Unit) {
        if (occupe) { dire("Attends la fin du travail en cours."); return }
        if (LaboService.enMarche) { dire("Attends la fin de l'enregistrement."); return }
        occupe = true
        stopper()
        Thread {
            try { f() } catch (e: Throwable) { dire("Erreur : ${e.message ?: e.javaClass.simpleName}") } finally { occupe = false }
        }.start()
    }

    // ---------- Voix et accents ----------

    private fun voixDe(a: Locale): List<Voice> = (tts?.voices ?: emptySet())
        .filter { it.locale.language == a.language && it.locale.country == a.country &&
            it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
        .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))

    private fun nomAccent(a: Locale): String = a.getDisplayName(Locale.FRENCH).replaceFirstChar { it.uppercase() }

    private fun majAccents() {
        val t = tts ?: return
        val lang = Locale.forLanguageTag(Langues.codeVoix(cible())).language
        accents = (t.voices ?: emptySet()).filter { it.locale.language == lang }
            .map { Locale(it.locale.language, it.locale.country) }.distinct()
            .filter { voixDe(it).isNotEmpty() }.sortedBy { nomAccent(it) }
        remplir(spAccent, accents.map { "${nomAccent(it)} (${voixDe(it).size} voix)" }, 0) { majVoix() }
        if (accents.isEmpty()) {
            voixH = emptyList(); voixF = emptyList()
            remplir(spHomme, emptyList(), 0) {}; remplir(spFemme, emptyList(), 0) {}
            dire("Aucune voix installée pour ${Langues.nom(cible())} : touche « Ajouter d'autres voix ».")
        }
    }

    private fun majVoix() {
        val a = accents.getOrNull(spAccent.selectedItemPosition) ?: return
        val l = voixDe(a)
        voixH = l.sortedBy { genre(it) != Analyse.HOMME }
        voixF = l.sortedBy { genre(it) != Analyse.FEMME }
        fun nom(v: Voice) = (when (genre(v)) { Analyse.HOMME -> "Homme"; Analyse.FEMME -> "Femme"; else -> "?" }) +
            " · ${v.name}" + if (v.isNetworkConnectionRequired) " (Internet)" else ""
        remplir(spHomme, voixH.map { nom(it) }, 0) {}
        remplir(spFemme, voixF.map { nom(it) }, 0) {}
        // Voix jamais mesurées : on les trie une fois, en silence
        if (!occupe && l.any { aMesurer(it) }) travail {
            dire("Tri des voix homme / femme...")
            trier(l)
            dire("Voix triées.")
            runOnUiThread { if (!ferme) majVoix() }
        }
    }

    private fun genre(v: Voice): Int? = prefs.getInt("gv_${v.name}", -1).takeIf { it >= 0 }
        ?: Analyse.genreVoix(prefs.getFloat("f0v_${v.name}", 0f))

    private fun aMesurer(v: Voice) = prefs.getFloat("f0v_${v.name}", 0f) == 0f && prefs.getInt("gv_${v.name}", -1) < 0

    /** Hors du fil principal : mesure les voix inconnues, puis (hommes d'abord, femmes d'abord). */
    private fun trier(l: List<Voice>): Pair<List<Voice>, List<Voice>> {
        val f = File(dossier, "tri.wav")
        for (v in l.filter { aMesurer(it) }) {
            val ok = synthese("1 2 3 4 5 6 7 8 9 10", v.name, 1f, 1f, f)
            prefs.edit().putFloat("f0v_${v.name}", (if (ok) Analyse.hauteurWav(f.readBytes()) else null) ?: -1f).apply()
        }
        return l.sortedBy { genre(it) != Analyse.HOMME } to l.sortedBy { genre(it) != Analyse.FEMME }
    }

    private fun fini(id: String?, ok: Boolean) { attentes.remove(id ?: return)?.let { it.second[0] = ok; it.first.countDown() } }

    /** Fait parler une voix dans un fichier et attend la fin (hors du fil principal). */
    private fun synthese(t: String, voix: String, vitesse: Float, hauteur: Float, f: File): Boolean {
        if (ferme) throw IllegalStateException("laboratoire fermé")
        val s = tts ?: return false
        s.voice = s.voices?.firstOrNull { it.name == voix } ?: return false
        s.setSpeechRate(vitesse); s.setPitch(hauteur)
        val id = "labo" + System.nanoTime()
        val attente = CountDownLatch(1) to BooleanArray(1)
        attentes[id] = attente
        f.delete()
        if (s.synthesizeToFile(t, Bundle(), f, id) != TextToSpeech.SUCCESS) { attentes.remove(id); return false }
        if (!attente.first.await(30, TimeUnit.SECONDS)) { attentes.remove(id); s.stop(); return false }
        return attente.second[0] && f.length() > 44
    }

    // ---------- Analyse de l'extrait ----------

    private fun extrait(): Labo.Son = LaboService.fichier(this).takeIf { it.exists() }?.let { Labo.lireWav(it.readBytes()) }
        ?: throw IllegalStateException("enregistre d'abord un extrait (étape 1)")

    private fun analyser() {
        val son = Labo.reechantillonner(extrait(), 16000)
        val l = Langues.trouver(source())
        val chemin = if (l.code == Langues.VOSK_INCLUS) StorageService.sync(this, "model-en-us", "model")
            else Modeles.telecharger(this, l) { dire("Téléchargement de l'écoute ${l.nom} : $it %") }.absolutePath
        dire("J'écoute l'extrait (${l.nom})...")
        val mots = ArrayList<Labo.Mot>()
        fun lire(json: String) {
            val a = JSONObject(json).optJSONArray("result") ?: return
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                mots.add(Labo.Mot(it.getString("word"), it.getDouble("start"), it.getDouble("end"), it.optDouble("conf", 1.0).toFloat()))
            }
        }
        val m = Model(chemin)
        try {
            val r = Recognizer(m, 16000f)
            try {
                r.setWords(true)
                val o = Labo.octets(son.pcm)
                var i = 0; var dernier = -1
                while (i < o.size) {
                    val bloc = o.copyOfRange(i, minOf(i + 8000, o.size))
                    if (r.acceptWaveForm(bloc, bloc.size)) lire(r.result)
                    i += bloc.size
                    val p = (i * 100L / o.size).toInt() / 5 * 5
                    if (p != dernier) { dernier = p; dire("J'écoute l'extrait : $p %") }
                }
                lire(r.finalResult)
            } finally { r.close() }
        } finally { m.close() }
        val ph = Labo.phrases(mots.filter { it.conf >= 0.3f }).map { Labo.mesurer(son, it) }
        if (ph.isEmpty()) throw IllegalStateException("aucune parole comprise. Vérifie la langue de la vidéo")
        phrases = ph
        traduire()
        dire("${ph.size} phrases prêtes. Passe à l'étape 3.")
    }

    /** Traduit si la langue du doublage a changé depuis la dernière fois. */
    private fun traduire() {
        val de = Langues.trouver(source()).code
        val vers = cible()
        val lignes = phrases.map { it.texte }
        val res = if (de == vers) lignes else {
            dire("Traduction vers ${Langues.nom(vers)}...")
            val a = TranslateLanguage.fromLanguageTag(de); val b = TranslateLanguage.fromLanguageTag(vers)
            if (a == null || b == null) throw IllegalStateException("traduction non prise en charge")
            val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(a).setTargetLanguage(b).build())
            try {
                Tasks.await(t.downloadModelIfNeeded(DownloadConditions.Builder().build()))
                lignes.map { Tasks.await(t.translate(it)) }
            } finally { t.close() }
        }
        trads = res; cibleTrads = vers
        val j = JSONArray()
        phrases.forEachIndexed { i, p -> j.put(JSONObject().put("d", p.debut).put("f", p.fin).put("t", p.texte).put("m", p.mots)
            .put("h", p.f0.toDouble()).put("e", p.energie.toDouble()).put("tr", res[i])) }
        File(dossier, "analyse.json").writeText(JSONObject().put("cible", vers).put("date", LaboService.fichier(this).lastModified()).put("l", j).toString())
        runOnUiThread { afficherPhrases() }
    }

    private fun charger() = try {
        val o = JSONObject(File(dossier, "analyse.json").readText())
        if (o.getLong("date") == LaboService.fichier(this).lastModified()) {
            val a = o.getJSONArray("l")
            val l = (0 until a.length()).map { a.getJSONObject(it) }
            phrases = l.map { Labo.Phrase(it.getLong("d"), it.getLong("f"), it.getString("t"), it.getInt("m"), it.getDouble("h").toFloat(), it.getDouble("e").toFloat()) }
            trads = l.map { it.getString("tr") }
            cibleTrads = o.getString("cible")
        }
        afficherPhrases()
    } catch (_: Exception) { }

    private fun afficherPhrases() {
        texte.text = phrases.take(6).mapIndexed { i, p -> "• ${p.texte}\n   → ${trads.getOrElse(i) { "" }}" }.joinToString("\n") +
            if (phrases.size > 6) "\n... et ${phrases.size - 6} autres phrases" else ""
        val l = trads.filter { it.isNotBlank() }
        remplir(spPhrase, l.map { it.take(60) }, 0) { phraseLibre.setText(l[it]) }
    }

    // ---------- Essais ----------

    private fun recette(): Recette? {
        val a = accents.getOrNull(spAccent.selectedItemPosition)
        val h = voixH.getOrNull(spHomme.selectedItemPosition); val f = voixF.getOrNull(spFemme.selectedItemPosition)
        if (a == null || h == null || f == null) { dire("Choisis d'abord une voix (étape 3)."); return null }
        return Recette(nomAccent(a), cible(), h.name, f.name, prefs.getInt("labo_vitesse", 110) / 100f,
            prefs.getInt("labo_hauteur", 100) / 100f, prefs.getInt("labo_emotions", 60), prefs.getInt("labo_fond", 25))
    }

    private fun lancer(f: () -> List<Recette>) = travail {
        if (phrases.isEmpty()) throw IllegalStateException("analyse d'abord l'extrait (étape 2)")
        if (cibleTrads != cible()) traduire()
        val son = extrait()
        val l = f()
        l.forEachIndexed { i, r -> creer(son, r, "Essai ${i + 1} sur ${l.size}") }
        dire("Terminé : écoute et note à l'étape 5.")
    }

    private fun creer(son: Labo.Son, r: Recette, titre: String) {
        fun genreDe(p: Labo.Phrase) = Analyse.genre(p.f0, prefs.getInt("seuil_femme", 165), prefs.getInt("seuil_enfant", 290),
            prefs.getInt("enfants", Analyse.ENFANTS_AUTO), prefs.getInt("seuil_fille", 330), prefs.getInt("defaut", Analyse.HOMME))
        val groupes = phrases.groupBy { genreDe(it) }
        val tmp = File(dossier, "voix.wav")
        val pistes = ArrayList<Labo.Piste>()
        phrases.forEachIndexed { i, p ->
            val t = trads[i]
            if (t.isBlank()) return@forEachIndexed
            dire("$titre : ${r.nom} (${i + 1}/${phrases.size})")
            val g = genreDe(p)
            val gr = groupes.getValue(g)
            val e = Analyse.emotion(p.f0, Labo.normale(gr.map { it.f0 }), p.energie, Labo.normale(gr.map { it.energie }),
                p.debit, Labo.normale(gr.map { it.debit }), r.emotions / 100f)
            val place = (phrases.getOrNull(i + 1)?.debut ?: son.dureeMs) - p.debut
            val v = maxOf(r.vitesse * e[2], Pistes.vitesseMin(t, place)).coerceAtMost(2.2f)
            if (synthese(t, if (Analyse.base(g) == Analyse.HOMME) r.homme else r.femme, v, r.hauteur * Analyse.montee(g) * e[1], tmp))
                Labo.lireWav(tmp.readBytes())?.let { pistes.add(Labo.Piste(p.debut, Labo.reechantillonner(it, son.taux), e[0])) }
        }
        if (pistes.isEmpty()) throw IllegalStateException("la voix « ${r.nom} » n'a pas répondu")
        val f = File(dossier, "essai_${System.currentTimeMillis()}.wav")
        f.writeBytes(Labo.wav(Labo.melanger(son, pistes, r.fond / 100f)))
        val o = JSONObject().put("nom", r.nom).put("fichier", f.name).put("note", 0).put("cible", r.cible).put("homme", r.homme)
            .put("femme", r.femme).put("vitesse", Math.round(r.vitesse * 100) / 100.0).put("hauteur", Math.round(r.hauteur * 100) / 100.0)
            .put("emotions", r.emotions).put("fond", r.fond)
        runOnUiThread { sauver(essais() + o); afficherEssais() }
    }

    private fun essais(): List<JSONObject> = try {
        val a = JSONArray(prefs.getString("labo_essais", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optInt("note") }
    } catch (_: Exception) { emptyList() }

    private fun sauver(l: List<JSONObject>) {
        // 20 essais au plus : on efface les moins bien notés
        val garde = if (l.size <= 20) l else l.sortedWith(compareByDescending<JSONObject> { it.optInt("note") }.thenByDescending { it.optString("fichier") }).take(20)
        l.filter { it !in garde }.forEach { File(dossier, it.optString("fichier")).delete() }
        prefs.edit().putString("labo_essais", JSONArray(garde).toString()).apply()
    }

    private fun afficherEssais() {
        listeEssais.removeAllViews()
        val l = essais()
        if (l.isEmpty()) listeEssais.addView(TextView(this).apply { text = "Aucun essai pour l'instant." })
        for (e in l) {
            val nom = e.optString("nom"); val fichier = e.optString("fichier")
            val t = TextView(this).apply { text = "$nom : ${e.optInt("note")}/10"; textSize = 16f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(14), 0, 0) }
            listeEssais.addView(t)
            listeEssais.addView(barre(10, e.optInt("note")) { n ->
                t.text = "$nom : $n/10"
                sauver(essais().onEach { if (it.optString("fichier") == fichier) it.put("note", n) })
            })
            val ligne = LinearLayout(this)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            ligne.addView(Button(this).apply { text = "Écouter"; setOnClickListener { jouer(File(dossier, fichier)) } }, lp)
            ligne.addView(Button(this).apply { text = "Utiliser"; setOnClickListener { utiliser(e) } }, lp)
            ligne.addView(Button(this).apply { text = "Effacer"; setOnClickListener {
                stopper(); File(dossier, fichier).delete()
                sauver(essais().filter { it.optString("fichier") != fichier }); afficherEssais()
            } }, lp)
            listeEssais.addView(ligne)
        }
    }

    /** Copie les réglages de cet essai dans le doublage en direct. */
    private fun utiliser(e: JSONObject) {
        val c = e.optString("cible")
        prefs.edit().putString("cible", c).putString("voix_homme_$c", e.optString("homme")).putString("voix_femme_$c", e.optString("femme"))
            .putFloat("vitesse", e.optDouble("vitesse", 1.2).toFloat()).putFloat("hauteur", e.optDouble("hauteur", 1.0).toFloat())
            .putInt("emotions", e.optInt("emotions")).putInt("volume_original", e.optInt("fond").coerceAtLeast(10)).apply()
        setResult(RESULT_OK)
        dire("« ${e.optString("nom")} » sera utilisé par le doublage en direct.")
    }

    // ---------- Lecture ----------

    /** Même fichier touché deux fois : on arrête. */
    private var enLecture: File? = null

    private fun jouer(f: File) {
        val meme = enLecture == f && lecteur?.isPlaying == true
        stopper()
        if (meme) return
        if (!f.exists()) { dire("Rien à écouter pour l'instant."); return }
        try {
            lecteur = MediaPlayer().apply { setDataSource(f.path); prepare(); start() }
            enLecture = f
        } catch (e: Exception) { dire("Lecture impossible : ${e.message}") }
    }

    private fun stopper() { lecteur?.release(); lecteur = null; enLecture = null }

    override fun onResume() {
        super.onResume()
        LaboService.ecouteur = { majEnregistrement() }
        if (LaboService.etat.isNotBlank()) majEnregistrement()
        if (tts?.voices != null && accents.isEmpty()) majAccents()
    }

    private var dateExtrait = 0L

    private fun majEnregistrement() {
        etat.text = LaboService.etat
        if (LaboService.enMarche) return
        LaboService.etat = ""
        val d = LaboService.fichier(this).lastModified()
        // Nouvel extrait : l'ancienne analyse ne vaut plus rien
        if (d != dateExtrait) { dateExtrait = d; phrases = emptyList(); trads = emptyList(); charger(); afficherPhrases() }
    }

    override fun onPause() { LaboService.ecouteur = null; stopper(); super.onPause() }

    override fun onDestroy() {
        ferme = true
        attentes.values.forEach { it.first.countDown() }
        tts?.shutdown()
        super.onDestroy()
    }
}
