package dev.freedive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskLengthSettingsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = context.taskLength
    private lateinit var host: Activity

    @After fun close() {
        inst.runOnMainSync {
            if (::host.isInitialized) host.finish()
            context.taskLength = previous
        }
    }

    @Test fun shortIsSelectedByDefaultAndAChoiceIsSaved() {
        context.getSharedPreferences("control_options", Context.MODE_PRIVATE).edit { remove("task_length") }
        host = inst.startActivitySync(Intent(context, PipSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        host.awaitCommandFocus()
        inst.runOnMainSync {
            val group = host.findViewById<RadioGroup>(R.id.task_length)
            assertEquals(R.id.task_short, group.checkedRadioButtonId)
            val extended = host.findViewById<RadioButton>(R.id.task_extended)
            assertTrue(extended.filterTouchesWhenObscured)
            extended.performClick()
            assertEquals(TaskLength.EXTENDED, context.taskLength)
            assertFalse(host.findViewById<RadioButton>(R.id.task_short).isChecked)
        }
    }
}
