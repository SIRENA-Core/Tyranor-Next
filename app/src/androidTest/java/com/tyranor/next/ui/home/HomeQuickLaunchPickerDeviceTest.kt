package com.tyranor.next.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.theme.TyranorNextTheme
import com.tyranor.next.ui.common.MotionDeviceAcceptance
import com.tyranor.next.ui.main.MainLibraryUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Covers the quick-launch empty slot picker in the explicitly enabled isolated motion installation. */
class HomeQuickLaunchPickerDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tappingAnEmptySlotListsLibraryGamesAndAddsThePickedOne() {
        MotionDeviceAcceptance.require()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = fixture("first")
        val second = fixture("second")
        var library by mutableStateOf(MainLibraryUiState(games = listOf(first, second), loaded = true))
        val toggled = mutableListOf<ScanGame>()
        nativeHome {
            compose.setContent {
                TyranorNextTheme {
                    HomeScreen(
                        libraryState = library,
                        onGameUpdated = {},
                        onGameDeleted = {},
                        onRecentRemoved = {},
                        onQuickLaunchToggle = { game ->
                            toggled += game
                            library = library.copy(quickLaunch = library.quickLaunch + game)
                            true
                        },
                    )
                }
            }
            compose.onNode(isDialog()).assertDoesNotExist()
            // 平板布局并排三个空位，紧凑布局只有一张空卡：点任意一个打开的都是同一个选择弹窗
            compose.onAllNodesWithText(context.getString(R.string.home_quick_launch))[0].performClick()
            compose.onNode(hasText(first.title) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            val secondRow = compose.onNode(hasText(second.title) and hasAnyAncestor(isDialog()))
            secondRow.assertIsDisplayed()

            secondRow.performClick()

            compose.onNode(isDialog()).assertDoesNotExist()
            assertEquals(listOf(second), toggled)
            compose.onNodeWithText(second.title).assertIsDisplayed()
        }
    }

    @Test
    fun emptySlotsBesideAnAddedGameSkipGamesAlreadyOnHome() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.resources.configuration.smallestScreenWidthDp >= 600)
        MotionDeviceAcceptance.require()
        val pinned = fixture("pinned")
        val free = fixture("free")
        val library = MainLibraryUiState(
            games = listOf(pinned, free),
            quickLaunch = listOf(pinned),
            loaded = true,
        )
        val toggled = mutableListOf<ScanGame>()
        nativeHome {
            compose.setContent {
                TyranorNextTheme {
                    HomeScreen(
                        libraryState = library,
                        onGameUpdated = {},
                        onGameDeleted = {},
                        onRecentRemoved = {},
                        onQuickLaunchToggle = { toggled += it; true },
                    )
                }
            }
            val addLabel = context.getString(R.string.home_quick_launch)
            compose.onNodeWithText(pinned.title).assertIsDisplayed()
            compose.onAllNodesWithText(addLabel).assertCountEquals(2)
            // 空位成为可点卡片后，加号的描述仍并入卡片节点：其它首页设备测试按它定位空位
            compose.onAllNodesWithContentDescription(context.getString(R.string.home_empty_slot_content_description))
                .assertCountEquals(2)

            compose.onAllNodesWithText(addLabel)[0].performClick()
            compose.onNode(hasText(free.title) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNode(hasText(pinned.title) and hasAnyAncestor(isDialog())).assertDoesNotExist()

            compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog()))
                .performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertTrue(toggled.isEmpty())
        }
    }

    @Test
    fun anEmptyLibraryShowsTheEmptyNoticeInsteadOfCandidates() {
        MotionDeviceAcceptance.require()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        nativeHome {
            compose.setContent {
                TyranorNextTheme {
                    HomeScreen(
                        libraryState = MainLibraryUiState(loaded = true),
                        onGameUpdated = {},
                        onGameDeleted = {},
                        onRecentRemoved = {},
                        onQuickLaunchToggle = { error("The library has no game to add") },
                    )
                }
            }
            compose.onAllNodesWithText(context.getString(R.string.home_quick_launch))[0].performClick()
            compose.onNode(hasText(context.getString(R.string.home_quick_launch_empty)) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()

            compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog()))
                .performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
    }

    @Test
    fun aPickerOpenedWhileTheLibraryLoadsFillsInOnceGamesArrive() {
        MotionDeviceAcceptance.require()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val game = fixture("late")
        var library by mutableStateOf(MainLibraryUiState(loaded = false))
        nativeHome {
            compose.setContent {
                TyranorNextTheme {
                    HomeScreen(
                        libraryState = library,
                        onGameUpdated = {},
                        onGameDeleted = {},
                        onRecentRemoved = {},
                        onQuickLaunchToggle = { true },
                    )
                }
            }
            compose.onAllNodesWithText(context.getString(R.string.home_quick_launch))[0].performClick()
            // 库还没加载完：不能把「暂无可添加的游戏」当成结论先亮出来
            compose.onNode(hasText(context.getString(R.string.home_quick_launch_empty)) and hasAnyAncestor(isDialog()))
                .assertDoesNotExist()

            compose.runOnIdle { library = MainLibraryUiState(games = listOf(game), loaded = true) }

            compose.onNode(hasText(game.title) and hasAnyAncestor(isDialog())).assertIsDisplayed()

            compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog()))
                .performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
    }

    private fun fixture(name: String) = ScanGame(
        title = "Picker fixture $name",
        uri = "content://home-picker-fixture/$name",
        engine = EngineType.UNKNOWN,
        launchTarget = "",
    )

    /** Runs [block] against the native home style and restores the previous selection afterwards. */
    private fun nativeHome(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val previousHomeStyle = AppSettingsStore.homeStyleState.value
        instrumentation.runOnMainSync {
            AppSettingsStore.homeStyleState.value = AppSettingsStore.HOME_STYLE_NATIVE
        }
        try {
            block()
        } finally {
            instrumentation.runOnMainSync {
                AppSettingsStore.homeStyleState.value = previousHomeStyle
            }
        }
    }
}
