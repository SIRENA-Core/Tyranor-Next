package com.tyranor.next.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.MinoriExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.MinoriSettings
import com.tyranor.next.ui.common.motion.PressSquishDefaults
import com.tyranor.next.ui.common.motion.pressSquish

@Composable
internal fun MinoriSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadMinori(context)) }
    ExternalHostSettingsPage(
        module = MinoriExternalEngineModule,
        title = R.string.engine_settings_minori_title,
        cardTitle = R.string.engine_settings_minori_card,
        hint = R.string.external_minori_settings_hint,
        onSave = { EngineSettingsStore.saveMinori(context, settings) },
    ) {
        MinoriSettingsRows(settings) { settings = it }
    }
}

/** 全局页与单游戏页共用；[global] 非空表示单游戏覆盖模式。 */
@Composable
internal fun MinoriSettingsRows(
    settings: MinoriSettings,
    global: MinoriSettings? = null,
    onChange: (MinoriSettings) -> Unit,
) {
    val isOverride = global != null
    val followGame = stringResource(R.string.engine_settings_host_follow_game)

    HostLanguageChoice(settings.gameLanguage, global?.gameLanguage, isOverride, followGame) {
        onChange(settings.copy(gameLanguage = it))
    }

    HostPercentChoice(R.string.engine_settings_minori_text_speed, settings.textSpeed, global?.textSpeed, isOverride, followGame) {
        onChange(settings.copy(textSpeed = it))
    }
    HostPercentChoice(R.string.engine_settings_minori_read_text_speed, settings.readTextSpeed, global?.readTextSpeed, isOverride, followGame) {
        onChange(settings.copy(readTextSpeed = it))
    }
    HostPercentChoice(R.string.engine_settings_minori_auto_speed, settings.autoSpeed, global?.autoSpeed, isOverride, followGame) {
        onChange(settings.copy(autoSpeed = it))
    }
    HostPercentChoice(R.string.engine_settings_host_bgm_volume, settings.bgmVolume, global?.bgmVolume, isOverride, followGame) {
        onChange(settings.copy(bgmVolume = it))
    }
    HostPercentChoice(R.string.engine_settings_host_voice_volume, settings.voiceVolume, global?.voiceVolume, isOverride, followGame) {
        onChange(settings.copy(voiceVolume = it))
    }
    HostPercentChoice(R.string.engine_settings_host_se_volume, settings.seVolume, global?.seVolume, isOverride, followGame) {
        onChange(settings.copy(seVolume = it))
    }

    // 三态开关：null = 全局页不下发 / 单游戏页跟随全局；未设置时开关停在宿主引擎的默认位置，摘要标明跟随对象。
    val followGlobalAndGame = stringResource(R.string.engine_settings_follow_global_with_value, followGame)
    val followGlobal = stringResource(R.string.engine_settings_follow_global)
    val restoreGlobal = stringResource(R.string.engine_settings_restore_follow_global)
    val restoreGame = stringResource(R.string.engine_settings_minori_restore_follow_game)

    @Composable
    fun toggle(
        @StringRes label: Int,
        value: Boolean?,
        globalValue: Boolean?,
        engineDefault: Boolean,
        onSet: (Boolean?) -> Unit,
    ) {
        OverrideSwitch(
            label = stringResource(label),
            global = globalValue ?: engineDefault,
            override = value,
            followSummary = when {
                !isOverride -> followGame
                globalValue == null -> followGlobalAndGame
                else -> followGlobal
            },
            restoreText = if (isOverride) restoreGlobal else restoreGame,
            modifier = Modifier.pressSquish(scale = PressSquishDefaults.RowScale),
            onSet = onSet,
        )
    }

    toggle(
        R.string.engine_settings_minori_stop_voice, settings.stopVoiceOnAdvance, global?.stopVoiceOnAdvance, false,
    ) { onChange(settings.copy(stopVoiceOnAdvance = it)) }
    toggle(R.string.engine_settings_minori_screen_effects, settings.screenEffects, global?.screenEffects, true) {
        onChange(settings.copy(screenEffects = it))
    }
    toggle(R.string.engine_settings_minori_sprite_animation, settings.spriteAnimation, global?.spriteAnimation, true) {
        onChange(settings.copy(spriteAnimation = it))
    }
    toggle(R.string.engine_settings_minori_quick_bar, settings.quickBar, global?.quickBar, true) {
        onChange(settings.copy(quickBar = it))
    }
}
