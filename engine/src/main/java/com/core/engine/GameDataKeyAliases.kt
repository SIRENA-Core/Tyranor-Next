package com.core.engine

import android.app.Activity
import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/**
 * 游戏路径与数据键的对照，由 App 主进程写入，引擎子进程只读。
 *
 * 单游戏设置镜像和时长检查点按数据键存放。绝大多数游戏的数据键就是它的路径，不在表里；
 * 只有换过路径，或与另一份档案同路径的游戏才有对照。读不到或损坏时一律按路径处理。
 *
 * 启动 Intent 已带键时以它为准：引擎进程被复用时，SharedPreferences 仍是进程启动时读入的旧内容。
 */
object GameDataKeyAliases {
    const val PREFS = "tyranor_game_data_keys"
    const val PLAYTIME = "playtime"
    const val SETTINGS = "settings"

    fun settingsKey(context: Context, gameUri: String): String =
        launched(context, gameUri, LaunchContract.SETTINGS_DATA_KEY) ?: read(context, gameUri, SETTINGS)

    fun playtimeKey(context: Context, gameUri: String): String =
        launched(context, gameUri, LaunchContract.PLAYTIME_DATA_KEY) ?: read(context, gameUri, PLAYTIME)

    private fun launched(context: Context, gameUri: String, extra: String): String? =
        (context as? Activity)?.intent?.takeIf { it.getStringExtra(LaunchContract.ROOT_URI) == gameUri }
            ?.getStringExtra(extra)?.takeIf(String::isNotBlank)

    private fun read(context: Context, gameUri: String, field: String): String {
        val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(gameUri, null) ?: return gameUri
        return try {
            JSONObject(text).optString(field).ifBlank { gameUri }
        } catch (_: JSONException) {
            gameUri
        }
    }
}
