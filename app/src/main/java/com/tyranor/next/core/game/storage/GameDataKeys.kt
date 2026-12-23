package com.tyranor.next.core.game.storage

import android.content.Context
import com.core.engine.GameDataKeyAliases
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONException
import org.json.JSONObject

/** 一份档案存放各项数据所用的键。旧版本留下的数据都以游戏路径为键，原样沿用。 */
internal data class GameKeys(val playtime: String, val settings: String, val notes: String, val guide: String) {
    val all: Set<String> get() = setOf(playtime, settings, notes, guide)

    companion object {
        fun of(key: String) = GameKeys(key, key, key, key)
    }
}

/** 新条目落库前先定下的档案 id 与数据键；登记档案时必须沿用。 */
internal data class DossierAssignment(val dossierId: String, val keys: GameKeys)

/**
 * 「库条目路径 → 数据键」的唯一入口。时长、单游戏设置、书笺和攻略的读写方只知道游戏路径，
 * 都经这里找到当前档案的数据，因此同一路径换了游戏也读不到上一份档案的内容。
 *
 * 档案表是事实源。这里只保存与路径不同的键，并同步到 [GameDataKeyAliases] 供引擎子进程读取；
 * 旧版本升级后没有任何对照，全部按路径读取，不需要迁移数据。
 */
internal object GameDataKeys {
    private val lock = Any()
    private val entries = MutableStateFlow<Map<String, GameKeys>?>(null)
    private var bound: Map<String, GameKeys> = emptyMap()
    private var assigned: Map<String, DossierAssignment> = emptyMap()

    /** 不访问数据库，可在任意线程调用。 */
    fun of(context: Context, gameUri: String): GameKeys = loaded(context)[gameUri] ?: GameKeys.of(gameUri)

    /** 关联或解除后自动换到新的键。 */
    fun observe(context: Context, gameUri: String): Flow<GameKeys> {
        loaded(context)
        return entries.map { it.orEmpty()[gameUri] ?: GameKeys.of(gameUri) }.distinctUntilChanged()
    }

    /**
     * 新条目发布到界面之前调用：从此刻起它只使用自己的键。落库失败时分配保留到下次登记或重启，
     * 不能因为别的写入失败就让排队中的条目退回路径。
     */
    fun assign(context: Context, assignments: Map<String, DossierAssignment>) {
        if (assignments.isEmpty()) return
        loaded(context)
        synchronized(lock) {
            assigned = assigned + assignments
            publishLocked(context)
        }
    }

    fun assignments(): Map<String, DossierAssignment> = synchronized(lock) { assigned }

    /**
     * 档案表提交后调用，[rows] 是全部档案。已经落库的路径以档案表为准，还没落库的分配继续有效。
     * 刚离库的路径仍指向原来的档案，迟到的写入不会落到同一路径更早的档案里。
     */
    fun publish(context: Context, rows: List<GameDossierEntity>) {
        loaded(context)
        synchronized(lock) {
            bound = rows.mapNotNull { row -> row.savesUri?.let { it to row.keys } }.toMap()
            assigned = assigned - rows.mapNotNullTo(HashSet()) { it.boundUri }
            publishLocked(context)
        }
    }

    @androidx.annotation.VisibleForTesting
    fun resetForTest() = synchronized(lock) {
        bound = emptyMap()
        assigned = emptyMap()
        entries.value = null
    }

    private fun publishLocked(context: Context) {
        val next = (bound + assigned.mapValues { it.value.keys }).filter { (uri, keys) -> keys != GameKeys.of(uri) }
        if (next == entries.value) return
        val editor = prefs(context).edit().clear()
        for ((uri, keys) in next) editor.putString(uri, encode(keys))
        // 引擎子进程随后就可能启动，等写盘完成。写失败时内存值仍然有效，下次启动会按档案表重写。
        editor.commit()
        entries.value = next
    }

    private fun loaded(context: Context): Map<String, GameKeys> = entries.value ?: synchronized(lock) {
        entries.value ?: prefs(context).all.mapNotNull { (uri, text) ->
            (text as? String)?.let { decode(uri, it) }?.let { uri to it }
        }.toMap().also {
            bound = it
            entries.value = it
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(GameDataKeyAliases.PREFS, Context.MODE_PRIVATE)

    private fun encode(keys: GameKeys): String = JSONObject()
        .put(GameDataKeyAliases.PLAYTIME, keys.playtime).put(GameDataKeyAliases.SETTINGS, keys.settings)
        .put("notes", keys.notes).put("guide", keys.guide).toString()

    private fun decode(uri: String, text: String): GameKeys? = try {
        val json = JSONObject(text)
        fun key(name: String) = json.optString(name).ifBlank { uri }
        GameKeys(key(GameDataKeyAliases.PLAYTIME), key(GameDataKeyAliases.SETTINGS), key("notes"), key("guide"))
    } catch (_: JSONException) {
        null
    }
}
