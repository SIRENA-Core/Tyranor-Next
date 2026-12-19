package com.tyranor.next.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.MajiroExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.MajiroSettings

@Composable
internal fun MajiroSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadMajiro(context)) }
    ExternalHostSettingsPage(
        module = MajiroExternalEngineModule,
        title = R.string.engine_settings_majiro_title,
        cardTitle = R.string.engine_settings_majiro_card,
        hint = R.string.external_majiro_settings_hint,
        onSave = { EngineSettingsStore.saveMajiro(context, settings) },
    ) {
        MajiroSettingsRows(settings) { settings = it }
    }
}

/** 全局页与单游戏页共用；[global] 非空表示单游戏覆盖模式。 */
@Composable
internal fun MajiroSettingsRows(
    settings: MajiroSettings,
    global: MajiroSettings? = null,
    onChange: (MajiroSettings) -> Unit,
) {
    val isOverride = global != null
    val followGame = stringResource(R.string.engine_settings_host_follow_game)

    HostLanguageChoice(settings.gameLanguage, global?.gameLanguage, isOverride, followGame) {
        onChange(settings.copy(gameLanguage = it))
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
}
