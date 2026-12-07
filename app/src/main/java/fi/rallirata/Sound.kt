package fi.rallirata

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import kotlin.math.max

/** SID-henkinen syntetisoitu moottori- ja sladiääni. */
class Sound : Runnable {
    @Volatile var enabled = true
    @Volatile var enginePitch = 0f   // Hz lisäys tyhjäkäynnin päälle
    @Volatile var engineVol = 0f     // 0..1
    @Volatile var skid = 0f          // 0..1
    @Volatile private var thump = 0
    @Volatile private var beepLeft = 0
    @Volatile private var beepFreq = 0.0
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread(this, "sound").also { it.start() }
    }

    fun stop() {
        running = false
        try { thread?.join(400) } catch (_: InterruptedException) {}
        thread = null
    }

    fun crash() { thump = SR / 5 }

    fun beep(high: Boolean) {
        beepFreq = if (high) 1320.0 else 660.0
        beepLeft = if (high) SR / 2 else SR / 6
    }

    override fun run() {
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SR)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            running = false
            return
        }
        track.play()
        val buf = ShortArray(512)
        val rnd = Random()
        var ph1 = 0.0
        var ph2 = 0.0
        var phB = 0.0
        var noise = 0f
        var vol = 0f
        var pitch = 0f
        while (running) {
            val on = enabled
            val targetVol = engineVol
            val targetPitch = enginePitch
            val sk = skid
            for (i in buf.indices) {
                vol += (targetVol - vol) * 0.0015f
                pitch += (targetPitch - pitch) * 0.002f
                val f = 38.0 + pitch
                ph1 += f / SR; if (ph1 >= 1.0) ph1 -= 1.0
                ph2 += f * 0.503 / SR; if (ph2 >= 1.0) ph2 -= 1.0
                // pulssiaalto + matala saha
                var s = (if (ph1 < 0.35) 0.55f else -0.45f) + (ph2.toFloat() * 2f - 1f) * 0.45f
                s *= 0.16f * vol
                val r = rnd.nextFloat() * 2f - 1f
                noise += (r - noise) * 0.45f
                s += noise * sk * 0.22f
                if (thump > 0) {
                    s += (rnd.nextFloat() * 2f - 1f) * 0.5f * (thump.toFloat() / (SR / 5))
                    thump--
                }
                if (beepLeft > 0) {
                    phB += beepFreq / SR; if (phB >= 1.0) phB -= 1.0
                    s += if (phB < 0.5) 0.12f else -0.12f
                    beepLeft--
                }
                buf[i] = if (on) (s * 32767f).toInt().coerceIn(-32768, 32767).toShort() else 0
            }
            track.write(buf, 0, buf.size)
        }
        try { track.stop() } catch (_: Exception) {}
        track.release()
    }

    companion object {
        const val SR = 22050
    }
}
