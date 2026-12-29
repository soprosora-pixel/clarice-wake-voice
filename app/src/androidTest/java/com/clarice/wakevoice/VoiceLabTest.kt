package com.clarice.wakevoice

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Uses private test preferences and generated PCM. No microphone, account or third-party app. */
class VoiceLabTest {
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
