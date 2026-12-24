package com.tyranor.next.core.game.scan

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import org.json.JSONException
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/**
 * Ikura GDL 作品目录与识别规则，与宿主 `IkuraCatalog`（上游 `ViLE::ProbeSUF` / `ProbeIdols`）对应。
 *
 * 上游只支持登记过的作品：仅有数据文件、SUF 的 `Key` 不在表内的目录不识别。作品表优先读已安装宿主的
 * `tyn/profiles.json`，读不到时用内置表。匹配步骤固定在宿主代码里，清单只提供作品数据。
 */
internal class IkuraGameCatalog private constructor(private val profiles: List<Profile>) {
    data class Profile(
        val id: String,
        val key: String,
        val title: String,
        val alternate: Alternate? = null,
    )

    /** `ProbeIdols` 的例外：不要求完整的数据文件组合，直接核对指定 SUF 的 `Key`。 */
    data class Alternate(val suf: String, val key: String, val require: String)

    fun containsProfile(id: String?): Boolean = profiles.any { it.id == id }

    /**
     * [files] 为游戏根目录的直接子文件，键为小写文件名。[headOf] 只对 SUF 调用。
     * 按目录表顺序逐部尝试，返回第一部命中的作品。
     */
    fun <T> match(files: Map<String, T>, headOf: (T) -> ByteArray?): Profile? {
        val hasData = ("ggd" in files && "isf" in files) || ("drsgrp" in files && "drssnr" in files)
        // game.suf 会被每部作品查到，只读一次。
        val keys = HashMap<String, String?>()
        fun keyOf(name: String): String? {
            if (name !in keys) keys[name] = files[name]?.let(headOf)?.let(::readKey)
            return keys[name]
        }

        return profiles.firstOrNull { profile ->
            val alternate = profile.alternate
            (hasData && matchesSuf(profile.key, files.keys, ::keyOf)) ||
                (alternate != null && alternate.require in files &&
                    keyOf(alternate.suf).equals(alternate.key, ignoreCase = true))
        }
    }

    /** 与上游一致：只核对按顺序找到的第一个 SUF，不逐个尝试。 */
    private fun matchesSuf(key: String, names: Set<String>, keyOf: (String) -> String?): Boolean {
        val suf = (listOf("game.suf") + KEY_SUFFIXES.map { "$key$it.suf".lowercase(Locale.ROOT) })
            .firstOrNull { it in names } ?: return false
        val value = keyOf(suf) ?: return false
        return KEY_SUFFIXES.any { value.equals(key + it, ignoreCase = true) }
    }

    companion object {
        /** 与 `IkuraHostContract.PACKAGE` 同值；保持扫描层与 external 层解耦。 */
        const val HOST_PACKAGE = "com.tyranor.next.ikuragdl"
        private const val ASSET_PATH = "tyn/profiles.json"
        private const val TAG = "IkuraGameCatalog"
        private const val MAX_JSON_BYTES = 256 * 1024
        private val KEY_SUFFIXES = listOf("", "d", "us", "ml")

        /** 同步自宿主 v0.1.0 的 `engine/ikuragdl/profiles.json`，顺序即探测顺序。 */
        val BUILTIN = IkuraGameCatalog(
            listOf(
                Profile("crescendo", "CRES", "Crescendo"),
                Profile("heartdr", "HEART", "Heart de Roommate"),
                Profile("virgin", "BLEED", "Virgin Roster"),
                Profile("sagara", "sagara", "The Sagara Family"),
                Profile("snow", "yuki", "Snow Sakura"),
                Profile("kanaokaeri", "kanaoka", "Kana ... Okaeri!"),
                Profile("kana", "kana", "Kana ~ Little Sister"),
                Profile("hitomi", "hitomi", "Hitomi -My Stepsister-"),
                Profile("catgirl", "koneko", "Cat Girl Alliance"),
                Profile("idols", "mesia", "Idols Galore!", Alternate("mesiaus.suf", "mesiaius", "isf")),
            ),
        )

        /** 最近一次扫描开始时的作品表。 */
        @Volatile
        var current: IkuraGameCatalog = BUILTIN
            private set

        fun refresh(context: Context) {
            current = load(context)
        }

        /** SUF 是 INI 文本：取第一个位于行首的 `Key=`，值一直到行尾，不去空格。 */
        internal fun readKey(suf: ByteArray): String? {
            val text = String(suf, Charsets.ISO_8859_1)
            // 扫描只读文件开头。读满时最后一行可能被截断，不能拿来比对。
            val complete = if (suf.size < EthornellArchiveProbe.MAX_BYTES) text else text.dropLastWhile { it != '\n' && it != '\r' }
            return complete.splitToSequence('\r', '\n')
                .firstOrNull { it.startsWith("Key=", ignoreCase = true) }
                ?.substring("Key=".length)
                ?.substringBefore('\u0000')
        }

        fun load(context: Context): IkuraGameCatalog = try {
            val assets = context.packageManager.getResourcesForApplication(HOST_PACKAGE).assets
            val bytes = assets.open(ASSET_PATH).use { input ->
                val buffer = ByteArray(MAX_JSON_BYTES + 1)
                var total = 0
                while (total < buffer.size) {
                    val n = input.read(buffer, total, buffer.size - total)
                    if (n < 0) break
                    total += n
                }
                buffer.copyOf(total)
            }
            val parsed = if (bytes.size > MAX_JSON_BYTES) null else parse(String(bytes, Charsets.UTF_8))
            if (parsed == null) Log.w(TAG, "ignoring invalid $ASSET_PATH from the host")
            parsed ?: BUILTIN
        } catch (_: PackageManager.NameNotFoundException) {
            BUILTIN
        } catch (_: FileNotFoundException) {
            BUILTIN
        } catch (e: IOException) {
            Log.w(TAG, "cannot read $ASSET_PATH from the host", e)
            BUILTIN
        } catch (e: RuntimeException) {
            Log.w(TAG, "cannot read $ASSET_PATH from the host", e)
            BUILTIN
        }

        /** 与宿主一样要求每一项完整；任何一项缺字段都放弃整份清单，由调用方用内置表。 */
        internal fun parse(text: String): IkuraGameCatalog? = try {
            val root = JSONObject(text)
            val items = root.getJSONArray("profiles")
            val profiles = (0 until items.length()).map { index ->
                val item = items.getJSONObject(index)
                val suf = item.optString("altSuf").lowercase(Locale.ROOT)
                Profile(
                    id = item.getString("id"),
                    key = item.getString("key"),
                    title = item.getString("title"),
                    alternate = if (suf.isEmpty()) null else Alternate(
                        suf, item.getString("altSufKey"), item.getString("altRequire").lowercase(Locale.ROOT),
                    ),
                )
            }
            val supported = root.optInt("schemaVersion") == 1 && root.optString("engine") == "ikuragdl"
            val complete = profiles.isNotEmpty() && profiles.none { it.id.isBlank() || it.key.isBlank() || it.title.isBlank() }
            if (supported && complete) IkuraGameCatalog(profiles) else null
        } catch (_: JSONException) {
            null
        }
    }
}
