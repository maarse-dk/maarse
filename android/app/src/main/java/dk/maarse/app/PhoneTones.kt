package dk.maarse.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The phone's own tones: tunes drawn in the same grid as the radio tones, kept on this phone and used as
 * notification sounds. Android plays a channel's sound from a file, so each tone is also written as a short
 * WAV file in the phone's Notifications folder; its spec ("uri:…") is what a kind of notification stores.
 */
object PhoneTones {
    const val MAX = 5
    /** Ids of own phone tones start here, apart from the radio's tone ids. */
    const val FIRST = 1000

    /** One of the phone's own tones. */
    data class Tone(val id: Int, val name: String, val notes: List<ToneRules.Note>, val spec: String)

    val list = MutableStateFlow<List<Tone>>(emptyList())

    /** Reads the stored tones. */
    fun load() {
        list.value = runCatching {
            val a = JSONArray(Node.prefs.phoneTones)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Tone(o.getInt("id"), o.getString("name"), ToneRules.notes(Base64.decode(o.getString("notes"), Base64.NO_WRAP)), o.optString("spec"))
            }
        }.getOrDefault(emptyList())
    }

    /** Saves the tones. */
    private fun store(all: List<Tone>) {
        val a = JSONArray()
        for (t in all) a.put(JSONObject().put("id", t.id).put("name", t.name).put("notes", Base64.encodeToString(ToneRules.bytes(t.notes), Base64.NO_WRAP)).put("spec", t.spec))
        Node.prefs.phoneTones = a.toString()
        list.value = all
    }

    /** The name of a stored sound spec when it is one of the own tones. */
    fun nameOf(spec: String): String? = list.value.firstOrNull { it.spec == spec && spec.isNotEmpty() }?.name

    /**
     * Saves a tone: in place of [id], else as a new one. Returns the id, or null when all places are taken or the
     * sound file could not be written.
     */
    fun save(ctx: Context, id: Int?, name: String, notes: List<ToneRules.Note>): Int? {
        val all = list.value.toMutableList()
        val at = all.indexOfFirst { it.id == id }
        if (at < 0 && all.size >= MAX) return null
        val newId = if (at >= 0) id!! else (FIRST until FIRST + 100).first { n -> all.none { it.id == n } }
        val spec = write(ctx, name, notes) ?: return null
        if (at >= 0) {
            val old = all[at]
            remove(ctx, old.spec)
            // Kinds that used the old file follow the new one.
            for ((kind, _) in Sounds.KINDS) if (Node.prefs.sound(kind) == old.spec) Node.prefs.setSound(kind, spec)
            all[at] = Tone(newId, name, notes, spec)
        } else all.add(Tone(newId, name, notes, spec))
        store(all)
        return newId
    }

    /** Deletes a tone; kinds that used it go back to the phone's sound. */
    fun delete(ctx: Context, id: Int) {
        val t = list.value.firstOrNull { it.id == id } ?: return
        for ((kind, _) in Sounds.KINDS) if (Node.prefs.sound(kind) == t.spec) Node.prefs.setSound(kind, "")
        remove(ctx, t.spec)
        store(list.value.filter { it.id != id })
    }

    /** Removes a tone's sound file. */
    private fun remove(ctx: Context, spec: String) {
        if (!spec.startsWith("uri:")) return
        runCatching {
            val u = android.net.Uri.parse(spec.removePrefix("uri:"))
            if (u.scheme == "file") File(u.path!!).delete() else ctx.contentResolver.delete(u, null, null)
        }
    }

    /** The tune as a 16-bit mono WAV, square waves with short fades so the notes do not click. */
    fun wav(notes: List<ToneRules.Note>, rate: Int = 22050): ByteArray {
        val total = ToneRules.total(notes)
        val pcm = ShortArray(total * rate / 1000)
        var at = 0
        for (n in notes) {
            val count = minOf(n.ms * rate / 1000, pcm.size - at)
            if (n.pitch != 0) {
                val f = 440.0 * Math.pow(2.0, (n.pitch - 69) / 12.0)
                val fade = minOf(count / 4, rate / 200)
                for (i in 0 until count) {
                    val gain = minOf(1.0, i / maxOf(1.0, fade.toDouble()), (count - i) / maxOf(1.0, fade.toDouble()))
                    val v = if ((i * f / rate) % 1.0 < 0.5) 1.0 else -1.0
                    pcm[at + i] = (v * gain * 9000).toInt().toShort()
                }
            }
            at += count
        }
        val out = ByteArrayOutputStream()
        /** Writes four bytes, low first. */
        fun int(v: Int) { out.write(v and 255); out.write(v shr 8 and 255); out.write(v shr 16 and 255); out.write(v shr 24 and 255) }
        /** Writes two bytes, low first. */
        fun short(v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }
        out.write("RIFF".toByteArray()); int(36 + pcm.size * 2); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); int(16); short(1); short(1); int(rate); int(rate * 2); short(2); short(16)
        out.write("data".toByteArray()); int(pcm.size * 2)
        for (v in pcm) short(v.toInt())
        return out.toByteArray()
    }

    /** Writes the sound file where Android's notification service can read it; returns its spec. */
    private fun write(ctx: Context, name: String, notes: List<ToneRules.Note>): String? = runCatching {
        val bytes = wav(notes)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "Maarse " + name + ".wav")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Notifications/Maarse")
                put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
            }
            val dst = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            ctx.contentResolver.openOutputStream(dst)!!.use { it.write(bytes) }
            "uri:$dst"
        } else {
            val f = File(ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_NOTIFICATIONS), "maarse-${System.currentTimeMillis()}.wav")
            f.writeBytes(bytes)
            "uri:" + android.net.Uri.fromFile(f)
        }
    }.getOrNull()
}
