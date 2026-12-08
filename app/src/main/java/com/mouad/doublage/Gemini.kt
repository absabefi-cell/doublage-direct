package com.mouad.doublage

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Voix expressive (facultative) avec la clé Gemini de l'utilisateur. Une phrase à la fois. */
object Gemini {
    private const val MODELE = "gemini-3.8-flash-tts"

    /** À appeler hors du fil principal. Renvoie un WAV. */
    fun parler(cle: String, texte: String, style: String, voix: String): ByteArray {
        val partie = JSONObject().put("text", texte)
        if (style.isNotBlank()) partie.put("speech_metadata", JSONObject().put("style", style))
        val corps = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(partie))))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("voice", voix))))
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODELE:generateContent").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20000; c.readTimeout = 90000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", cle)
            c.outputStream.use { it.write(corps.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) {
                val t = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val m = try { JSONObject(t).getJSONObject("error").getString("message") } catch (_: Exception) { "" }
                throw IllegalStateException(if (code == 429) "limite Gemini atteinte (429). $m".take(250) else "Gemini a répondu $code. $m".take(250))
            }
            val rep = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val d = rep.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data")
            val o = Base64.decode(d, Base64.DEFAULT)
            // Sans en-tête : son brut à 24 kHz
            return if (o.size > 4 && String(o, 0, 4, Charsets.ISO_8859_1) == "RIFF") o else Labo.entete(o.size, 24000) + o
        } finally { c.disconnect() }
    }
}
