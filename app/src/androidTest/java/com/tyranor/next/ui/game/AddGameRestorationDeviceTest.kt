package com.tyranor.next.ui.game

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.R
import com.tyranor.next.core.game.manual.AndroidAppGames
import com.tyranor.next.core.game.manual.AndroidAppGames.InstalledApp
import com.tyranor.next.theme.TyranorNextTheme
import com.tyranor.next.ui.common.MotionDeviceAcceptance
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test

/** Rebuilds the real dialog compositions with fresh package listings and no library writes. */
class AddGameRestorationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun button(id: Int) = compose.onNodeWithText(context.getString(id))
    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun androidQueryAndPackageSurviveFailedReloadAndRetry() {
        MotionDeviceAcceptance.require(enhanced = null)
        val app = InstalledApp("Fixture Game", "fixture.game")
        val loads = AtomicInteger()
        var existing by mutableStateOf(emptySet<String>())
        val restore = StateRestorationTester(compose)
        restore.setContent {
            TyranorNextTheme {
                AndroidGameAddDialog(existing, {}, { error("Must not write to the library") }, loadApps = {
                    if (loads.incrementAndGet() == 2) null else listOf(app, InstalledApp("Other", "other.app"))
                })
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("Fixt")
        awaitText(app.packageName)
        compose.onNodeWithText(app.packageName).performClick()
        button(R.string.common_confirm).assertIsEnabled()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Fixt").assertExists()
        awaitText(context.getString(R.string.common_retry))
        button(R.string.common_confirm).assertIsNotEnabled()
        button(R.string.common_retry).performClick()
        awaitText(app.packageName)
        button(R.string.common_confirm).assertIsEnabled()
        // A game added elsewhere while the dialog was open must no longer be confirmable.
        compose.runOnIdle { existing = setOf(AndroidAppGames.uriFor(app.packageName)) }
        button(R.string.common_confirm).assertIsNotEnabled()
    }

    @Test
    fun addGameOffersFolderScanAndAndroidApps() {
        MotionDeviceAcceptance.require(enhanced = null)
        compose.setContent {
            TyranorNextTheme {
                AddGameDialog(onDismiss = {}, onAddFolder = {}, onAddAndroid = {})
            }
        }
        button(R.string.game_add_folder).assertExists()
        button(R.string.game_add_android).assertExists()
        button(R.string.common_cancel).assertExists()
        val inDialog = hasAnyAncestor(hasText(context.getString(R.string.game_add_dialog_title)))
        val cancel = hasText(context.getString(R.string.common_cancel))
        compose.onAllNodes(inDialog and hasClickAction() and !cancel).assertCountEquals(2)
    }
}
