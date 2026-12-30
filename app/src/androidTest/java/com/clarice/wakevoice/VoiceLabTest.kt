package com.clarice.wakevoice

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Uses private test preferences and generated PCM. No microphone, account or third-party app. */
class VoiceLabTest {
    @Test fun localSpeechRoundTrip() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val voice = OfflineVoice(ctx)
        try {
            val phrase = "Olá. Bom dia. Hoje o céu está azul e o dia está bonito."
            val longText = List(11) { phrase }.joinToString(" ")
            val parts = OfflineVoice.chunks(longText)
            assertTrue(parts.size > 1 && parts.all { it.length <= 140 })
            assertEquals(longText, parts.joinToString(" "))
            val rendered = voice.render(phrase)
            val samples = rendered.samples
            assertTrue(samples.size > rendered.sampleRate)
            assertTrue(samples.all { it.isFinite() } && samples.any { kotlin.math.abs(it) > 0.002f })
            val count = (samples.size.toLong() * 16000 / rendered.sampleRate).toInt()
            val input = java.nio.ByteBuffer.allocate((count + 12000) * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val x = samples[(i.toLong() * rendered.sampleRate / 16000).toInt()]
                input.putShort((x.coerceIn(-1f, 1f)*32767f).toInt().toShort())
            }
            val decoded = voice.decode(input.array())
            assertTrue("No text from local synthesis", decoded.isNotBlank())
            assertTrue(voice.decode(ByteArray(32000)).isBlank())
        } finally {
            voice.close()
        }
    }

    @Test fun captureAndNameCorrection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = PhoneDirectory.speechNames(context)
        val key = SpeechNames.normalized("Lina Moira.")
        val original = prefs.getString(key, null)
        try {
            assertTrue(prefs.edit().putString(key, "Lina Moreira").commit())
            val order = VoiceOrder.parse("Envie um oi pra Lina Moira.")
            val corrected = SpeechNames.apply(prefs.all, order, false)
            assertEquals("Lina Moreira", corrected.who)
            assertEquals("oi", corrected.text)
            assertEquals(VoiceOrder.Op.SEND, corrected.op)
            assertEquals("Lina Moira.", SpeechNames.apply(prefs.all, VoiceOrder.follow("Lina Moira."), false).text)
            val input = VoiceCapture()
            val outputs = (0 until 44).mapNotNull { i ->
                val voice = i < 12 || i in 20..31
                input.push(ByteArray(2560), if (voice) 600.0 else 1.0, i < 16, false, false, 1L)
            }
            val audio = outputs.single()
            assertTrue(audio.overlap)
            assertEquals(44 * 2560, audio.pcm.size)
        } finally {
            prefs.edit().putString(key, original).commit()
        }
    }
}
