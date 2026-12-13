package io.nekohasekai.sagernet.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.databinding.LayoutImportBinding
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupImportModeInstrumentedTest {
    @Test fun modeStaysExclusiveAndAppendLeavesSettingsOut() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val choices = LayoutImportBinding.inflate(activity.layoutInflater)
                val mode = BackupImportMode(choices)
                assertTrue(choices.backupConfigurations.isChecked)
                assertFalse(choices.backupRules.isChecked)
                assertFalse(choices.backupSettings.isChecked)
                assertTrue(choices.importOverwrite.isChecked)
                assertFalse(choices.importAppend.isChecked)
                assertFalse(choices.importRecovery.isChecked)
                assertFalse(mode.recover)
                assertNull(choices.importOverwrite.background)
                assertNull(choices.importAppend.background)
                choices.importOverwrite.performClick()
                assertTrue(choices.importOverwrite.isChecked)
                choices.backupSettings.performClick()
                assertTrue(choices.backupSettings.isChecked)

                repeat(2) {
                    choices.importAppend.performClick()
                    assertTrue(mode.append)
                    assertTrue(choices.importAppend.isChecked)
                    assertFalse(choices.importOverwrite.isChecked)
                    assertFalse(choices.backupSettings.isChecked)
                    assertFalse(choices.backupSettings.isEnabled)
                }
                repeat(2) {
                    choices.importRecovery.performClick()
                    assertTrue(mode.recover)
                    assertTrue(mode.append)
                    assertTrue(choices.importRecovery.isChecked)
                    assertFalse(choices.importAppend.isChecked)
                    assertFalse(choices.importOverwrite.isChecked)
                    assertFalse(choices.backupSettings.isEnabled)
                    assertFalse(choices.backupSettings.isChecked)
                }
                choices.importOverwrite.performClick()
                assertFalse(mode.append)
                assertFalse(mode.recover)
                assertFalse(choices.importAppend.isChecked)
                assertTrue(choices.importOverwrite.isChecked)
                assertTrue(choices.backupSettings.isEnabled)
                assertTrue(choices.backupSettings.isChecked)
            }
        }
    }
}
