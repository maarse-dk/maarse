package dk.maarse.app

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only our own call notification can answer a ringing call, not another app through the exported activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AnswerCallTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    /** An intent to the class [name] with the "call" extra set to "answer". */
    private fun answer(name: String) = Intent().setClassName(app, name).putExtra("call", "answer")

    /** The exported activity ignores the extra; the alias takes it. */
    @Test
    fun onlyTheAliasAnswers() {
        assertFalse(MainActivity.answersCall(answer(MainActivity::class.java.name)))
        assertFalse(MainActivity.answersCall(Intent().putExtra("call", "answer")))
        assertFalse(MainActivity.answersCall(null))
        assertTrue(MainActivity.answersCall(answer(MainActivity.ANSWER_ACTIVITY)))
    }

    /** The manifest keeps the alias private to this app and points it at the main activity. */
    @Test
    fun theAliasIsNotExported() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity.ANSWER_ACTIVITY), 0)
        assertFalse(info.exported)
        assertEquals(MainActivity::class.java.name, info.targetActivity)
    }
}
