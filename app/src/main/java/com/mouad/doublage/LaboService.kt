package com.mouad.doublage

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.io.RandomAccessFile

/** Laboratoire : enregistre seulement le son de la vidéo (1 à 3 minutes), puis s'arrête tout seul. */
class LaboService : Service() {

    companion object {
        @Volatile var enMarche = false
        @Volatile var etat = ""
        var ecouteur: (() -> Unit)? = null
        fun fichier(c: android.content.Context) = File(c.filesDir, "labo/extrait.wav")
        private const val CAPTURE = 48000
    }

    private val principal = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    @Volatile private var actif = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            if (actif) actif = false else stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        if (enMarche) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("labo", "Laboratoire de son", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, notif("Préparation..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("code", 0), data)
        if (p == null) { stopSelf(); return START_NOT_STICKY }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { actif = false } }, principal)
        enMarche = true
        actif = true
        val secondes = intent.getIntExtra("secondes", 60)
        Thread { enregistrer(p, secondes) }.start()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun enregistrer(p: MediaProjection, secondes: Int) {
        var rec: AudioRecord? = null
        val tmp = File(filesDir, "labo/extrait.part")
        var message: String
        try {
            tmp.parentFile?.mkdirs()
            val config = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val min = AudioRecord.getMinBufferSize(CAPTURE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(CAPTURE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(min, 16384) * 2)
                .setAudioPlaybackCaptureConfig(config).build()
            rec = r
            r.startRecording()
            dire("J'attends le son : lance ta vidéo.")
            val buf = ShortArray(4096)
            val demi = ShortArray(2048)
            val total = Labo.TAUX * secondes
            var ecrit = 0
            var affiche = -1
            val debut = System.currentTimeMillis()
            RandomAccessFile(tmp, "rw").use { f ->
                f.setLength(0)
                f.write(Labo.entete(0, Labo.TAUX))
                while (actif && ecrit < total) {
                    // Blocs complets : la moyenne de 2 échantillons ramène 48 kHz à 24 kHz
                    val n = r.read(buf, 0, buf.size)
                    if (n < 0) throw IllegalStateException("lecture du son ($n)")
                    if (ecrit == 0) {
                        // Le chrono part quand la vidéo fait vraiment du son
                        if ((0 until n).none { buf[it] > 200 || buf[it] < -200 }) {
                            if (System.currentTimeMillis() - debut > 180_000) break
                            continue
                        }
                    }
                    val m = minOf(n / 2, total - ecrit)
                    for (i in 0 until m) demi[i] = ((buf[2 * i] + buf[2 * i + 1]) / 2).toShort()
                    f.write(Labo.octets(demi.copyOf(m)))
                    ecrit += m
                    val s = (total - ecrit) / Labo.TAUX
                    if (s != affiche) { affiche = s; dire("Enregistrement : encore $s s") }
                }
                f.seek(0)
                f.write(Labo.entete(ecrit * 2, Labo.TAUX))
            }
            if (ecrit < Labo.TAUX * 5) {
                tmp.delete()
                message = "Presque aucun son capté. Essaie avec l'app YouTube : certaines applis bloquent la capture."
            } else {
                val fin = fichier(this)
                fin.delete()
                if (!tmp.renameTo(fin)) throw IllegalStateException("impossible d'enregistrer le fichier")
                message = "Extrait de ${ecrit / Labo.TAUX} s enregistré. Reviens dans le laboratoire."
            }
        } catch (e: Exception) {
            tmp.delete()
            message = "Enregistrement impossible : ${e.message}"
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            rec?.release()
        }
        principal.post {
            actif = false
            enMarche = false
            etat = message
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            ecouteur?.invoke()
            stopSelf()
        }
    }

    private fun dire(t: String) {
        etat = t
        principal.post {
            if (!enMarche) return@post
            getSystemService(NotificationManager::class.java).notify(2, notif(t))
            ecouteur?.invoke()
        }
    }

    private fun notif(t: String): Notification = Notification.Builder(this, "labo")
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle("Laboratoire de son").setContentText(t).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 5, Intent(this, LaboActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
        .addAction(Notification.Action.Builder(null, "Arrêter", PendingIntent.getService(this, 6,
            Intent(this, LaboService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)).build())
        .build()

    override fun onDestroy() {
        actif = false
        enMarche = false
        try { projection?.stop() } catch (_: Exception) {}
        super.onDestroy()
    }
}
