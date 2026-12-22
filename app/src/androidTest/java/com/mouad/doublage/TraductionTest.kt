package com.mouad.doublage

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Sur un vrai Android : chaque langue de film se traduit en français et en arabe. */
@RunWith(AndroidJUnit4::class)
class TraductionTest {
    @Test fun chaqueLangueDeFilm() {
        val phrases = mapOf(
            "en" to "Where is my brother?", "tr" to "Kardeşim nerede?", "ko" to "내 동생은 어디에 있습니까?",
            "es" to "¿Dónde está mi hermano?", "fr" to "Où est mon frère ?")
        for ((de, phrase) in phrases) for (vers in listOf("fr", "ar")) {
            if (de == vers) continue
            val t = Translation.getClient(TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.fromLanguageTag(de)!!)
                .setTargetLanguage(TranslateLanguage.fromLanguageTag(vers)!!).build())
            try {
                Tasks.await(t.downloadModelIfNeeded(), 4, TimeUnit.MINUTES)
                val r = Tasks.await(t.translate(phrase), 1, TimeUnit.MINUTES)
                println("TRADUCTION $de > $vers : $r")
                assertTrue("$de > $vers : « $r »", r.isNotBlank() && r != phrase)
                if (vers == "ar") assertTrue("$de > ar : « $r »", r.any { it in '\u0600'..'\u06FF' })
            } finally { t.close() }
        }
    }
}
