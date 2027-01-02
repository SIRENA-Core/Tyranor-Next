package com.tyranor.next.ui.common

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.BuildConfig
import com.tyranor.next.MainActivity
import com.tyranor.next.R
import com.tyranor.next.core.settings.AppIcon
import com.tyranor.next.core.settings.AppIconSwitcher
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.ui.common.motion.MotionMode
import com.tyranor.next.ui.patch.KrkrOnlinePatchActivity
import com.tyranor.next.ui.settings.PerGameSettingsActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies isolated startup and permission-result contracts without launching games or permission UI. */
class MotionActivityInitializationDeviceTest {
    /** Resolve the installed manifest, toggle each actual launcher alias, and restore its prior state. */
    @Suppress("DEPRECATION")
    @Test
    fun launcherIconSwitchUsesInstalledAliasesAndRetainsOneResolvableEntry() {
        MotionDeviceAcceptance.require(enhanced = null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        // Include disabled components so this also covers an installation currently using the classic icon.
        val manifestLaunchers = packageManager.queryIntentActivities(
            launcherIntent,
            PackageManager.MATCH_DISABLED_COMPONENTS,
        ).map { it.activityInfo }
        val aliases = manifestLaunchers.filter { it.targetActivity == MainActivity::class.java.name }
        assertEquals("The installed manifest must expose all icon choices", 3, aliases.size)
        val expectedLabel = when {
            context.applicationInfo.labelRes != R.string.app_name -> context.applicationInfo.loadLabel(packageManager)
            BuildConfig.HOLIDAY_EVENT == "NEW_YEAR" -> "Tyranor NewYear"
            BuildConfig.HOLIDAY_EVENT == "CHRISTMAS" -> "Tyranor Xmas"
            else -> context.getString(R.string.app_name)
        }
        assertEquals(BuildConfig.HOLIDAY_EVENT == "CHRISTMAS", BuildConfig.HOLIDAY_LAUNCH_THEME)
        for (alias in aliases) {
            assertEquals(expectedLabel.toString(), alias.loadLabel(packageManager).toString())
        }
        fun component(alias: android.content.pm.ActivityInfo) = ComponentName(alias.packageName, alias.name)
        val aliasComponents = aliases.map(::component).toSet()
        val originalStates = aliases.associate { alias ->
            component(alias).let { it to packageManager.getComponentEnabledSetting(it) }
        }
        // Debug builds also expose tool launchers, such as LeakCanary. They are not icon aliases.
        val otherStates = manifestLaunchers.map(::component).filterNot { it in aliasComponents }
            .associateWith { packageManager.getComponentEnabledSetting(it) }
        val enabledTools = packageManager.queryIntentActivities(launcherIntent, 0)
            .map { component(it.activityInfo) }.filterNot { it in aliasComponents }.toSet()
        fun assertToolLaunchersUnchanged(resolved: List<ComponentName>) {
            assertEquals("Icon switching must retain unrelated tool entries", enabledTools,
                resolved.filterNot { it in aliasComponents }.toSet())
            otherStates.forEach { (tool, state) ->
                assertEquals("Icon switching must not alter a debug tool", state,
                    packageManager.getComponentEnabledSetting(tool))
            }
        }
        try {
            for (icon in AppIcon.entries + AppIcon.DEFAULT) {
                AppIconSwitcher.apply(context, icon)
                val alias = aliases.single { it.name == context.packageName + icon.alias }
                val expected = component(alias)
                val expectedIcons = when (icon) {
                    AppIcon.DEFAULT -> when (BuildConfig.HOLIDAY_EVENT) {
                        "NONE" -> setOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)
                        "CHRISTMAS" -> setOf(R.mipmap.ic_launcher_xmas)
                        "NEW_YEAR" -> setOf(R.mipmap.ic_launcher_new_year)
                        else -> error("Unknown holiday event")
                    }
                    AppIcon.CLASSIC -> setOf(R.mipmap.ic_launcher_classic, R.mipmap.ic_launcher_classic_round)
                    AppIcon.CHRISTMAS -> setOf(R.mipmap.ic_launcher_xmas)
                }
                assertTrue("Launcher must use the selected artwork", alias.icon in expectedIcons)
                val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
                    .map { component(it.activityInfo) }
                assertEquals("Each switch must leave one business icon alias", listOf(expected),
                    resolved.filter { it in aliasComponents })
                assertToolLaunchersUnchanged(resolved)
                val expectedIntent = Intent(launcherIntent).setComponent(expected)
                val launchActivity = packageManager.resolveActivity(expectedIntent, 0)!!.activityInfo
                assertEquals(expected, component(launchActivity))
                assertEquals(MainActivity::class.java.name, launchActivity.targetActivity)
                // Applying the same setting again must preserve the resolved launch target.
                AppIconSwitcher.apply(context, icon)
                assertEquals(expected, component(packageManager.resolveActivity(expectedIntent, 0)!!.activityInfo))
                assertToolLaunchersUnchanged(packageManager.queryIntentActivities(launcherIntent, 0)
                    .map { component(it.activityInfo) })
            }
        } finally {
            originalStates.forEach { (alias, state) ->
                packageManager.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP)
            }
        }
        originalStates.forEach { (alias, state) ->
            assertEquals("The test must restore the original launcher state", state, packageManager.getComponentEnabledSetting(alias))
        }
    }

    /** An unanswered request stays distinct from a real denial so only explicit answers become permanent. */
    @Test
    fun notificationPermissionContractDistinguishesInterruptionFromExplicitAnswers() {
        MotionDeviceAcceptance.require(enhanced = null)
        val contract = ActivityResultContracts.RequestMultiplePermissions()
        assertTrue(contract.parseResult(Activity.RESULT_CANCELED, null).isEmpty())
        assertTrue(contract.parseResult(Activity.RESULT_OK, Intent()).isEmpty())
        for (grantResult in listOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED)) {
            val data = Intent()
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS, arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS, intArrayOf(grantResult))
            assertEquals(
                mapOf(Manifest.permission.POST_NOTIFICATIONS to (grantResult == PackageManager.PERMISSION_GRANTED)),
                contract.parseResult(Activity.RESULT_OK, data),
            )
        }
    }

}
