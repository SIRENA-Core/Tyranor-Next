package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.core.engine.EnginePrefs
import com.tyranor.next.core.game.storage.GameLibraryRepository
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 日志标签（导入/恢复这类文件操作的失败归因，见各 `Log.w` 调用点）。 */
private const val TAG = "RpgmRtp"

/**
 * RTP 导入被拒的原因（类型化错误码，不带文案）。
 *
 * core 层禁止把本地化文案当返回值（AGENTS.md 错误处理协议）：此处只给类型与数值，
 * 可展示文案由 UI 层组装（见 `ui/settings/RpgMakerRtpMessages.kt`）。
 *
 * 导入入口直接返回本类型（null = 成功），不再维护「最近一次失败原因」这类全局状态：
 * 全局槽在并发/连续导入下会把上一次的原因挂到本次失败上，也让调用方必须记住「先读返回值
 * 再读原因」的隐式顺序。
 */
sealed interface RtpImportRejection {

    /** 条目数超过上限。 */
    data class EntryCountExceeded(val count: Int, val limit: Int) : RtpImportRejection

    /** 单条目解压后超过上限。 */
    data class EntrySizeExceeded(val size: Long, val limit: Long) : RtpImportRejection

    /** 累计解压量超过上限。 */
    data class TotalSizeExceeded(val size: Long, val limit: Long) : RtpImportRejection

    /** 目标文件系统可用空间不足（写入前用 StatFs 检测；[requiredBytes] 为所需字节，[availableBytes] 为当前可用字节）。 */
    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) : RtpImportRejection

    /** 无法创建目录（参数为目录名或条目名）。 */
    data class DirectoryCreateFailed(val name: String) : RtpImportRejection

    /**
     * 读写失败（源不可读、临时目录创建失败、替换目标失败等）。
     *
     * [name] 为相关路径/目录名，便于用户定位是「选错了目录」还是源文件损坏。
     */
    data class IoFailed(val name: String) : RtpImportRejection

    /** 源里没有任何可导入内容（空 zip / 空目录，或全被元数据过滤掉）。 */
    data object EmptyArchive : RtpImportRejection
}

/**
 * RTP 状态（core→ui 类型化协议；文案由 UI 组装）。
 *
 * 区分应用私有目录不存在、无权限/不可读、未导入、已导入与中断恢复未收尾，便于 UI 在目录
 * 不可读时提示用户重新选择，而不是笼统显示「未导入」或要求安装外置模块。
 */
sealed interface RtpStatus {
    data object Imported : RtpStatus
    data object NotImported : RtpStatus
    data object DirectoryMissing : RtpStatus
    data object Unreadable : RtpStatus
    data object RecoveryPending : RtpStatus
}

/**
 * 字体来源（core→ui 类型化协议；文案由 UI 组装）。
 *
 * 区分「用户导入的字体」与「随包/上游内嵌开源字体」，便于 UI 明确来源，也避免把商业字体
 * 误认为随包资源。随包字体当前是 mkxp-z 内嵌的 Liberation Sans（开源），不在 runtime-data 中。
 */
sealed interface MkxpFontSource {
    data class UserImport(val legacyPath: Boolean) : MkxpFontSource
    data object BundledOpenSource : MkxpFontSource
    data object DefaultFont : MkxpFontSource
}

/**
 * mkxp-z 运行环境管理（RTP / 自定义字体）。
 *
 * RTP 统一存放在应用私有目录：`<externalFilesDir 或 filesDir>/mkxp_rtp/<RPGXP|RPGVX|RPGVXACE>/app`
 * （通常即 `Android/data/<包名>/files/mkxp_rtp/...`）。不再读写 `/sdcard/JoiPlay/RTP`，也不自动
 * 迁移旧 JoiPlay 路径下的文件（用户明确要求不迁移）；内置宿主只读挂载应用私有目录中的 RTP。
 * 自定义字体新导入落应用私有目录 `files/mkxp_fonts/imported`，旧 `JoiPlay/fonts` 仅保留只读来源识别；
 * `imported/` 中不再被任何设置引用的孤儿字体由本对象按引用集合安全清理。
 *
 * 所有方法允许失败，且失败一律以**类型化结果**表达（`RtpImportRejection?` / null 或
 * `Boolean` / `String?`），由调用方按非致命处理；界面文案在 ui 层组装。
 */
object MkxpRuntimeEnvironment {
    /** 应用私有 RTP 根目录名：`<externalFilesDir 或 filesDir>/mkxp_rtp`。 */
    private const val RTP_PRIVATE_ROOT = "mkxp_rtp"
    private const val FONT_PARENT = "JoiPlay/fonts"
    private const val FONT_ROOT_DIR = "mkxp_fonts"
    private const val FONT_IMPORTED_DIR = "imported"

    /**
     * 自动清理只删除早于该年龄的未引用导入字体，给可能仍在编辑的草稿/并发导入留出宽限；
     * 显式放弃或替换的已知路径通过 candidatePaths 立即清理。
     */
    private const val STALE_IMPORTED_FONT_AGE_MS = 24L * 60L * 60L * 1000L

    private val PER_GAME_FONT_SETTING_KEYS = listOf(
        PerGameSettingsStore.F_MKXP_CUSTOM_FONT,
        PerGameSettingsStore.F_RPG_CUSTOM_FONT,
    )

    /** 字体清理的进程级后台作用域：页面销毁/取消后仍能完成已排队的清理（与 GameDossiers 同策略）。 */
    private val fontCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 导入临时目录名前缀（**每次导入唯一**，见 [newImportTempDir]）。
     *
     * 历史实现用固定名 `.import_tmp`：两次导入同时进行时，后者会 `deleteRecursively()`
     * 删掉前者正在写入的目录，先提交者把两次内容**混合** rename 成 `app`（`isRtpImported`
     * 仍报「已导入」），后提交者以「读写失败：.import_tmp」失败。因此临时目录必须逐次唯一。
     */
    internal const val IMPORT_TEMP_DIR = ".import_tmp"

    /**
     * 陈旧临时目录的老化阈值：超过该年龄才在下次导入/清除时清理。
     *
     * 不清「新鲜」的临时目录是有意为之——它可能是并发的另一次导入正在写入的目录
     * （UI 有在途守卫，但守卫之外仍可能并发），删掉它等于让那次导入失败。
     */
    private const val STALE_IMPORT_TEMP_AGE_MS = 24L * 60L * 60L * 1000L

    /** 同进程内并发导入的序号；配合每进程随机盐保证唯一（纯 JVM 单测也可用，不依赖 android.os）。 */
    private val importTempSeq = java.util.concurrent.atomic.AtomicInteger(0)

    /** 每进程随机盐：跨进程（多开/残留进程）并发导入同样不会撞名。 */
    private val importTempSalt = java.util.UUID.randomUUID().toString().take(8)

    /** 备份式替换用的旧目录暂存名（与 [IMPORT_TEMP_DIR] 同层，替换成功即删）。 */
    private const val IMPORT_BACKUP_DIR = ".import_backup"

    /**
     * 提交标记名（与 [IMPORT_BACKUP_DIR] 同层）。
     *
     * 备份式替换在「旧目录已移开、新内容未顶上」之间被杀时，`target` 缺失而旧数据在
     * 备份里，尚可归位；但 `copyRecursively` 只拷了一半就被杀时，`target` 存在且非空，
     * 仅凭目录是否存在无法与「完整导入」区分。因此替换期间先落 `.importing` 标记，
     * 成功收尾才删除——**标记存在即表示 target 不可信**（见 [recoverPendingImport]）。
     */
    private const val IMPORT_MARKER_FILE = ".importing"

    /**
     * 恢复/提交/清除共用 `.import_backup`、`.importing` 这两个固定名，是同一台状态机：
     * 导入在 IO 线程、`isRtpImported`/清除在 UI 线程，交错会互相踩踏（如把「替换中」的
     * 半成品 target 判成有效、或把刚写下的标记当残留删掉），因此这三段必须互斥。
     */
    private val importLock = Any()

    /**
     * 在途导入登记：`rtpDirName(gameType) → 该子类型下所有在途导入的临时目录`（进程级，
     * 跨设置页重建存活）。
     *
     * 用途见 [clearRtp]：清除必须能识别「同子类型有导入正在写」，否则会删掉别人的临时目录，
     * 让那次导入以残缺内容提交。导入结束（成功/失败/异常）在 `finally` 里注销。
     *
     * 三条约定（第八轮复审修正）：
     *  - **键按 [rtpDirName] 归一**：与目录名同源。否则同一子类型的两种拼写（大小写/前后空白）
     *    各登记一份，而 `clearRtp` 只认其中一种，等于没有互斥。
     *  - **值是集合而非单个 File**：同子类型允许两次导入并发（UI 置灰只是便利，可被页面重建绕过）。
     *    单个 File 时键上只留**最后一次**登记：后登记者若先结束，它的注销会摘掉整条键，让先登记
     *    （仍在途）的那次「无登记」，清除便能删掉它正在写的目录。反过来（先登记者先结束）时，
     *    条件注销 `remove(key, value)` 与当前值不匹配、是空操作，缺陷才不显现。
     *  - **登记/注销与 [clearRtp] 的检查互斥**（[importLock]）：登记在锁内、且早于临时目录的
     *    `mkdirs`，因此「清除通过检查 → 删除所有临时目录」与「导入登记 → 建目录」不可能交错；
     *    长耗时的解压仍在锁外，不会把清除阻塞住（提交段在锁内，但 `renameTo` 成功时是 O(1)，
     *    只有当 rename 失败退回整目录 `copyRecursively` 时才会长时间占锁）。
     *
     * `internal` 仅为单测可注入（生产只由 zip/目录两条导入路径写入）。
     */
    internal val inFlightImports =
        java.util.concurrent.ConcurrentHashMap<String, MutableSet<File>>()

    // 用户挑选的 RTP 包解压上限。数值与 NativePluginInstaller.unzipSafely **不同**
    // （那边是 32 条目 / 512MiB 总量，面向内置插件包）：RTP 是整包素材，条目数与总量
    // 都大得多，因此这里给到 10 万条目 / 4GiB、单条目同为 256MiB
    // （早期版本用 2 万 / 1GiB，对含音频的整包素材偏紧，属功能收窄）。
    // 三者都只是为了拦住 zip 炸弹（高压缩比）这一类构造，正常素材包远不会触及。
    private const val MAX_ZIP_ENTRIES = 100_000
    private const val MAX_ENTRY_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 4L * 1024L * 1024L * 1024L
    private const val ZIP_BUFFER_SIZE = 64 * 1024
    private const val ZIP_EOCD_SIGNATURE = 0x06054B50
    private const val ZIP_CEN_SIGNATURE = 0x02014B50
    private const val ZIP_EOCD_SIZE = 22
    private const val ZIP_EOCD_SCAN_BYTES = 65_535 + ZIP_EOCD_SIZE
    private const val ZIP_CEN_HEADER_SIZE = 46
    private const val ZIP32_SENTINEL = 0xFFFFFFFFL
    private const val ZIP16_SENTINEL = 0xFFFF
    /** 无法读取中央目录时按压缩包大小保守估算未压缩体积的倍数。 */
    private const val ZIP_FALLBACK_COMPRESSED_FACTOR = 3L
    /** 解压过程中按此字节间隔复查剩余空间。 */
    private const val SPACE_CHECK_INTERVAL_BYTES = 16L * 1024L * 1024L

    private val FONT_EXTENSIONS = listOf(".ttf", ".ttc", ".otf", ".otc")

    fun rtpDirName(gameType: String): String = when (gameType.trim().lowercase(Locale.ROOT)) {
        "rpgmxp", "rpgxp" -> "RPGXP"
        "rpgmvx", "rpgvx" -> "RPGVX"
        "rpgmvxace", "rpgvxace" -> "RPGVXACE"
        "mkxp-z", "mkxpz" -> "mkxp-z"
        else -> "RPGVXACE"
    }

    /**
     * 应用私有 RTP 根目录（`<externalFilesDir 或 filesDir>/mkxp_rtp`）。
     *
     * 不读取、不写入、也不迁移旧 `/sdcard/JoiPlay/RTP`；外部存储不可用时退回 `context.filesDir`。
     */
    fun rtpBaseDir(context: Context): File {
        val app = context.applicationContext ?: context
        val base = app.getExternalFilesDir(null) ?: app.filesDir
        return File(base, RTP_PRIVATE_ROOT)
    }

    /** 某子类型的 RTP 根目录（`<mkxp_rtp>/<RPGXP|RPGVX|RPGVXACE>`）。 */
    fun rtpDir(context: Context, gameType: String): File =
        rtpDirAt(rtpBaseDir(context), gameType)

    /** [rtpDir] 的可测重载：以 [rtpBaseRoot] 为 `<...>/mkxp_rtp` 根。 */
    internal fun rtpDirAt(rtpBaseRoot: File, gameType: String): File =
        File(rtpBaseRoot, rtpDirName(gameType))

    /**
     * RTP 根目录（`.../<子类型>/app`）。
     *
     * 顺带做一次**待替换现场的归位**：备份式替换若在「旧目录已改名、新内容未顶上」之间
     * 被杀，这里把旧目录放回去。少了这一步，[isRtpImported] 会报「未导入」、游戏也读不到
     * RTP，而盘上其实还留着完整的旧数据。归位是幂等的（目标已有效时不做任何事）。
     */
    fun rtpAppDir(context: Context, gameType: String): File =
        rtpAppDirAt(rtpDir(context, gameType))

    /** [rtpAppDir] 的可测重载：以 [root] 为 `<子类型>` 目录。 */
    internal fun rtpAppDirAt(root: File): File {
        val dir = File(root, "app")
        recoverPendingImport(dir)
        return dir
    }

    /**
     * RTP 根目录（`.../<子类型>/app`），**仅在无未收尾现场时**返回。
     *
     * 与 [rtpAppDir] 的区别：归位失败（如「标记已删、备份 rename 回 target 失败」留下
     * 「无标记 + 仅备份 + target 缺失」）时返回 null。**会向 app 目录写入**的调用方必须用本
     * 方法——若此时先把 target 建成非空（如 mkdirs + 写 sf.sf2），下一次恢复会把备份当成
     * 「已成功替换的陈旧孤儿」删掉，旧 RTP 永久丢失。
     *
     * 可测重载：以 [root] 为 `<子类型>` 目录，[delete] 可注入失败。
     */
    internal fun rtpAppDirIfReady(
        root: File,
        delete: (File) -> Boolean = { it.deleteRecursively() },
    ): File? {
        val dir = File(root, "app")
        return if (recoverPendingImport(dir, delete)) dir else null
    }

    /**
     * 把中断的替换留下的现场归位（幂等）。
     *
     * 现场有两种形态：
     *  - **提交标记 `.importing`**：上一次替换未正常收尾，`target` 可能是半成品（备份式
     *    替换在「旧目录已改名、新内容未顶上」之间被杀，或 `copyRecursively` 只拷了一半）。
     *    有备份 → 删掉半成品 target、把备份归位；无备份 → 首次导入的半成品，无旧数据可
     *    保护，整体清除（连同标记）。
     *  - **仅备份（旧版遗留）**：目标缺失**或为空目录**、备份在 → 归位备份。目标为空目录
     *    只可能是上次替换在 `copyRecursively` 刚建目录就被杀留下的半成品，备份才是完整
     *    旧数据；[isRtpImported] 只看目录非空，不归位会让它误报「未导入」。
     *
     * **删除失败必须中止恢复**：半成品 target 删不掉时若继续删标记、声称成功，下次恢复
     * 会把「非空 target + 备份」判成「已成功替换的残留」而删掉备份——那是盘上唯一的旧
     * 数据。此时保留「标记 + 备份」现场，等下次重试（[delete] 可注入以便测试）。
     *
     * @return false = 现场无法收拾（备份路径被占等），调用方应放弃本次替换（不丢数据）
     */
    internal fun recoverPendingImport(
        target: File,
        delete: (File) -> Boolean = { it.deleteRecursively() },
    ): Boolean = synchronized(importLock) {
        val parent = target.parentFile ?: return@synchronized false
        val backup = File(parent, IMPORT_BACKUP_DIR)
        val marker = File(parent, IMPORT_MARKER_FILE)
        if (marker.exists()) {
            if (backup.exists()) {
                if (target.exists() && !delete(target)) return@synchronized false
                if (!marker.delete()) return@synchronized false
                if (!backup.renameTo(target)) return@synchronized false
            } else {
                if (target.exists() && !delete(target)) return@synchronized false
                if (!marker.delete()) return@synchronized false
            }
            return@synchronized true
        }
        if (backup.exists()) {
            if (!target.exists() || target.listFiles()?.isEmpty() == true) {
                // 目标缺失或为空目录：备份是唯一旧数据（或完整旧数据），归位
                if (target.exists() && !delete(target)) return@synchronized false
                if (!backup.renameTo(target)) return@synchronized false
            } else {
                // 目标有效：备份是上一次已成功替换的残留（成功路径清理失败留下的孤儿）。
                // 删不掉会占住 .import_backup 路径，使后续 target.renameTo(backup) 失败并
                // 被迫走「删旧数据」分支——直接返回失败更安全（不丢数据）
                if (!delete(backup)) return@synchronized false
            }
        }
        return@synchronized true
    }

    /** RTP 是否已导入（app 目录存在且非空）。保留旧布尔入口，新代码用 [rtpStatus] 区分不可读/目录不存在。 */
    fun isRtpImported(context: Context, gameType: String): Boolean =
        rtpStatus(context, gameType) == RtpStatus.Imported

    /**
     * 读取应用私有目录中的 RTP 状态（类型化协议，文案由 UI 组装）。
     *
     * 先做一次中断替换的归位；归位失败返回 [RtpStatus.RecoveryPending]，不会把半成品报成
     * 「已导入」。可能触盘，调用方须在 IO 线程执行。
     */
    fun rtpStatus(context: Context, gameType: String): RtpStatus =
        classifyRtpStatus(rtpDir(context, gameType))

    /** [rtpStatus] 的可测重载：以 [root] 为 `<子类型>` 目录，可注入删除/可读/列目录能力。 */
    internal fun classifyRtpStatus(
        root: File,
        delete: (File) -> Boolean = { it.deleteRecursively() },
        readable: (File) -> Boolean = { it.canRead() },
        list: (File) -> List<File>? = { it.listFiles()?.toList() },
    ): RtpStatus {
        val dir = File(root, "app")
        if (!recoverPendingImport(dir, delete)) return RtpStatus.RecoveryPending
        if (!root.exists()) return RtpStatus.DirectoryMissing
        if (!root.isDirectory) return RtpStatus.Unreadable
        if (!readable(root)) return RtpStatus.Unreadable
        if (list(root) == null) return RtpStatus.Unreadable
        if (!dir.exists()) return RtpStatus.NotImported
        if (!dir.isDirectory) return RtpStatus.Unreadable
        if (!readable(dir)) return RtpStatus.Unreadable
        val children = list(dir) ?: return RtpStatus.Unreadable
        return if (children.isEmpty()) RtpStatus.NotImported else RtpStatus.Imported
    }

    /**
     * RTP 清除结果（core→ui 类型化协议；文案由 UI 组装）。
     *
     * [IMPORT_IN_FLIGHT] 是独立分支而不是并入 [FAILED]：清除与在途导入并发时，把导入的临时
     * 目录删掉会让它拿着残缺内容继续提交（把半成品装成 `app` 并删掉备份），必须直接拒绝。
     */
    enum class RtpClearResult {
        /** 已清除（或本就未导入）。 */
        CLEARED,

        /** IO 失败（标记/备份/app 任一步删不掉），可让用户重试。 */
        FAILED,

        /** 该子类型有导入在途：此时不得触碰导入现场，等导入结束后再清除。 */
        IMPORT_IN_FLIGHT,
    }

    /**
     * 清除该子类型的 RTP（仅删 `app` 层级，保留同目录其余用户内容）。
     *
     * 顺带清理备份与提交标记：只删 `app` 的话，中断替换留下的备份会在下次
     * [recoverPendingImport] 时被**归位**——用户看到「清除成功却又回来了」。
     * 顺序：先删标记（标记在则恢复逻辑会把备份归位），再删备份，最后删 app；
     * 任一步失败都返回 [RtpClearResult.FAILED] 让用户重试，不留半个现场。
     *
     * **与在途导入的互斥由本类承担**（[inFlightImports] 进程级登记），不依赖 UI 的按钮置灰：
     * 后者可被「退出/重建设置页」「导入 A 期间又导入 B」绕过，而这里删掉别人正在写的临时
     * 目录会让那次导入以残缺内容提交。同子类型（含大小写/空白变体，键按 [rtpDirName] 归一）
     * 有登记时直接返回 [RtpClearResult.IMPORT_IN_FLIGHT]。
     *
     * 互斥是**完整**的：登记在 [importLock] 内、且早于导入侧的 `mkdirs`（见
     * [registerInFlightImport]），所以本方法的「查登记 → 按 `Long.MAX_VALUE` 清空临时目录」
     * 与「另一次导入登记 → 建临时目录」不可能交错。正因如此，走到清理临时目录这一步时同目录内
     * 不可能有在途导入，残留只可能是崩溃留下的半成品，可以全清。
     */
    fun clearRtp(context: Context, gameType: String): RtpClearResult =
        clearRtpIn(rtpDir(context, gameType), gameType)

    /** [clearRtp] 的可测重载：以 [root] 为 `<子类型>` 目录。 */
    internal fun clearRtpIn(root: File, gameType: String): RtpClearResult = synchronized(importLock) {
        if (hasInFlightImport(gameType)) return@synchronized RtpClearResult.IMPORT_IN_FLIGHT
        val appDir = File(root, "app")
        val backup = File(root, IMPORT_BACKUP_DIR)
        val marker = File(root, IMPORT_MARKER_FILE)
        deleteStaleImportTemps(root, keep = null, staleBefore = Long.MAX_VALUE)
        if (marker.exists() && !marker.delete()) return@synchronized RtpClearResult.FAILED
        if (backup.exists() && !backup.deleteRecursively()) return@synchronized RtpClearResult.FAILED
        if (!appDir.exists()) return@synchronized RtpClearResult.CLEARED
        return@synchronized if (appDir.deleteRecursively()) RtpClearResult.CLEARED else RtpClearResult.FAILED
    }

    /**
     * 该子类型是否有导入在途。
     *
     * 供 UI 恢复「导入中」态：Composable 里的在途标记会随页面重建丢失，而导入在 IO 线程
     * 继续跑（阻塞式文件 IO 不响应协程取消）。
     */
    fun isRtpImportInFlight(gameType: String): Boolean = hasInFlightImport(gameType)

    /** 在途判定（键按 [rtpDirName] 归一；[clearRtp] 在 [importLock] 内复用本判定）。 */
    private fun hasInFlightImport(gameType: String): Boolean =
        inFlightImports[inFlightKey(gameType)]?.isNotEmpty() == true

    /** 在途登记键：与 [rtpDir] 的目录名同源，保证同一子类型的任意拼写命中同一条登记。 */
    private fun inFlightKey(gameType: String): String = rtpDirName(gameType)

    /**
     * 登记一次在途导入（**锁内**，与 [clearRtp] 的「查登记 → 清临时目录」互斥）。
     *
     * 调用方必须在登记**之后**再创建临时目录：这样「清除已清完全部临时目录」与「导入建目录」
     * 不可能交错——要么清除先跑完（此时目录尚未创建，不会被删），要么清除看到本登记而拒绝。
     * `internal` 供单测注入。
     */
    internal fun registerInFlightImport(gameType: String, temp: File) {
        synchronized(importLock) {
            inFlightImports.getOrPut(inFlightKey(gameType)) { newInFlightSet() }.add(temp)
        }
    }

    /**
     * 注销一次在途导入（**锁内**）。
     *
     * 只在集合为空时摘除键：同子类型两次导入并发时，先结束者的注销不得把仍在途的那次
     * 一并清掉（否则清除会删掉它正在写的目录）。`internal` 供单测注入。
     */
    internal fun unregisterInFlightImport(gameType: String, temp: File) {
        synchronized(importLock) {
            val key = inFlightKey(gameType)
            val set = inFlightImports[key] ?: return@synchronized
            set.remove(temp)
            if (set.isEmpty()) inFlightImports.remove(key, set)
        }
    }

    /** 并发集合：登记/注销在锁内，但 [isRtpImportInFlight] 会被 UI 线程无锁读取。 */
    private fun newInFlightSet(): MutableSet<File> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * 分配本次导入专用的临时目录（`<parent>/.import_tmp.<盐><序号>`）。
     *
     * 唯一性是并发导入不互相破坏的前提：两次导入各写各的目录，提交段再由
     * [commitImportTemp] 的 `importLock` 串行化替换 `app`。
     * 不用 `android.os.Process.myPid()`：纯 JVM 单测（本文件大量语义都靠它锚定）无法调用。
     */
    internal fun newImportTempDir(parent: File): File =
        File(parent, "$IMPORT_TEMP_DIR.$importTempSalt${importTempSeq.incrementAndGet()}")

    /**
     * 清理**陈旧**的导入临时目录（[newImportTempDir] 的产物之外的兄弟目录不动）。
     *
     * 兼容历史固定名 `.import_tmp`（旧版本崩溃残留）一并纳入清理范围。
     *
     * @param keep 当前在途的临时目录（若有），永不删除。
     * @param staleBefore 修改时间早于该时刻才算陈旧；默认「一天前」，避免删掉并发的
     *   另一次导入正在写入的目录（它一定是刚创建的）。清除路径传 [Long.MAX_VALUE] 表示全清。
     */
    internal fun deleteStaleImportTemps(
        parent: File,
        keep: File?,
        staleBefore: Long = System.currentTimeMillis() - STALE_IMPORT_TEMP_AGE_MS,
    ) {
        parent.listFiles { file ->
            file.isDirectory &&
                (file.name == IMPORT_TEMP_DIR || file.name.startsWith("$IMPORT_TEMP_DIR."))
        }?.forEach { dir ->
            if (keep != null && dir.absolutePath == keep.absolutePath) return@forEach
            if (dir.lastModified() >= staleBefore) return@forEach
            dir.deleteRecursively()
        }
    }

    /**
     * 从 SAF zip 导入 RTP：先估算未压缩总量并检查目标文件系统剩余空间，再解压到临时目录 → 拍平单层根目录 → 替换 `app`。
     *
     * 空间不足时返回 [RtpImportRejection.InsufficientSpace]，在创建临时目录之前拒绝，不触碰既有 RTP。
     *
     * @return null 表示成功；否则为类型化拒绝原因（文案由 UI 组装）
     */
    fun importRtpZip(context: Context, gameType: String, uri: Uri): RtpImportRejection? {
        val app = context.applicationContext ?: context
        val sourceName = uri.lastPathSegment ?: "zip"
        val (compressedSize, estimate) = estimateZipFromUri(app, uri)
        val plannedBytes = when (estimate) {
            is ZipSizeEstimate.Known -> estimate.totalUncompressedBytes
            is ZipSizeEstimate.Rejected -> return estimate.rejection
            ZipSizeEstimate.Unavailable -> compressedSize?.let {
                safeMultiply(it, ZIP_FALLBACK_COMPRESSED_FACTOR)
            } ?: -1L
        }
        return importRtpWithTemp(
            gameType = gameType,
            targetRoot = rtpDir(app, gameType),
            plannedBytes = plannedBytes,
            availableBytes = ::statFsAvailableBytes,
            spaceCheckIntervalBytes = SPACE_CHECK_INTERVAL_BYTES,
            sourceName = sourceName,
        ) { temp, guard ->
            val input = app.contentResolver.openInputStream(uri)
                ?: return@importRtpWithTemp RtpImportRejection.IoFailed(sourceName)
            input.use { extractZipStream(it.buffered(), temp, spaceGuard = guard) }
        }
    }

    /**
     * 可测的 ZIP 导入入口：直接消费输入流，使用 [targetRoot] 作为 `<子类型>` 目录。
     * 与 [importRtpZip] 共用空间预检、临时目录、提交与清理流程。
     */
    internal fun importRtpZipFromStream(
        gameType: String,
        targetRoot: File,
        input: InputStream,
        plannedBytes: Long = -1L,
        availableBytes: (File) -> Long? = ::statFsAvailableBytes,
        spaceCheckIntervalBytes: Long = SPACE_CHECK_INTERVAL_BYTES,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_UNCOMPRESSED_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
    ): RtpImportRejection? = importRtpWithTemp(
        gameType = gameType,
        targetRoot = targetRoot,
        plannedBytes = plannedBytes,
        availableBytes = availableBytes,
        spaceCheckIntervalBytes = spaceCheckIntervalBytes,
        sourceName = "zip",
    ) { temp, guard ->
        input.use {
            extractZipStream(
                it.buffered(), temp, maxEntries, maxEntryBytes, maxTotalBytes, guard,
            )
        }
    }

    /** 从 SAF 目录树导入 RTP：先估算目录总量并检查剩余空间，再递归复制 → 拍平单层根目录 → 替换 `app`。 */
    fun importRtpTree(context: Context, gameType: String, treeUri: Uri): RtpImportRejection? {
        val app = context.applicationContext ?: context
        val sourceName = treeUri.lastPathSegment ?: "tree"
        val source = try {
            DocumentFile.fromTreeUri(app, treeUri)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return RtpImportRejection.IoFailed(sourceName)
        val estimate = TreeEstimate()
        try {
            estimateDocumentTree(
                source, MAX_ZIP_ENTRIES, MAX_ENTRY_UNCOMPRESSED_BYTES, MAX_TOTAL_UNCOMPRESSED_BYTES, estimate,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // 估算失败不阻断导入：后续复制阶段会给出具体类型化失败
        }
        estimate.rejection?.let { return it }
        // 目录树估算未得到任何字节（空目录或 provider 未报大小）：按保守 1 字节确保预检仍会读取 StatFs
        val plannedBytes = if (estimate.totalBytes > 0L) estimate.totalBytes else 1L
        return importRtpTreeFromSource(
            gameType = gameType,
            targetRoot = rtpDir(app, gameType),
            plannedBytes = plannedBytes,
            availableBytes = ::statFsAvailableBytes,
            spaceCheckIntervalBytes = SPACE_CHECK_INTERVAL_BYTES,
            sourceName = sourceName,
        ) { temp, guard ->
            copyDocumentTree(app, source, temp, spaceGuard = guard)
        }
    }

    /** 可测的目录树导入入口：由 [writeContent] 负责写入临时目录，共用空间预检与提交清理流程。 */
    internal fun importRtpTreeFromSource(
        gameType: String,
        targetRoot: File,
        plannedBytes: Long,
        availableBytes: (File) -> Long? = ::statFsAvailableBytes,
        spaceCheckIntervalBytes: Long = SPACE_CHECK_INTERVAL_BYTES,
        sourceName: String = "tree",
        writeContent: (temp: File, spaceGuard: ImportSpaceGuard) -> RtpImportRejection?,
    ): RtpImportRejection? = importRtpWithTemp(
        gameType = gameType,
        targetRoot = targetRoot,
        plannedBytes = plannedBytes,
        availableBytes = availableBytes,
        spaceCheckIntervalBytes = spaceCheckIntervalBytes,
        sourceName = sourceName,
        writeContent = writeContent,
    )

    /**
     * ZIP/目录导入共用的临时目录与提交流程。
     *
     * 空间预检在创建临时目录之前执行：拒绝时不创建临时目录、不触碰旧 `app`，也不留下任何现场。
     * 写入期间由 [ImportSpaceGuard] 按间隔复查剩余空间，异常时中止并清理临时目录。
     */
    internal fun importRtpWithTemp(
        gameType: String,
        targetRoot: File,
        plannedBytes: Long,
        availableBytes: (File) -> Long?,
        spaceCheckIntervalBytes: Long,
        sourceName: String,
        writeContent: (temp: File, spaceGuard: ImportSpaceGuard) -> RtpImportRejection?,
    ): RtpImportRejection? {
        var created: File? = null
        return try {
            val target = File(targetRoot, "app")
            val parent = target.parentFile ?: return RtpImportRejection.IoFailed(target.path)
            val guard = ImportSpaceGuard(plannedBytes, availableBytes, spaceCheckIntervalBytes)
            // 预检必须在创建任何目录/临时目录之前：拒绝时不得破坏旧 RTP 或留下临时目录
            guard.checkBeforeWrite(parent)?.let { return it }
            // 恢复中断替换现场（幂等）；归位失败时不得向 target 写入（会破坏唯一旧数据）
            if (rtpAppDirIfReady(targetRoot) == null) return RtpImportRejection.IoFailed(target.name)
            if (!parent.exists() && !parent.mkdirs()) return RtpImportRejection.IoFailed(parent.name)
            // 本次导入专属临时目录（并发导入各写各的，不共用固定名）
            val temp = newImportTempDir(parent)
            created = temp
            // 登记在途：清除（clearRtp）据此拒绝，避免删掉正在写入的临时目录。
            // 登记在锁内且早于下面的 mkdirs（见 registerInFlightImport）
            registerInFlightImport(gameType, temp)
            deleteStaleImportTemps(parent, keep = temp)
            temp.deleteRecursively()
            if (!temp.mkdirs()) return RtpImportRejection.IoFailed(temp.name)
            writeContent(temp, guard)?.let { return it }
            commitImportTemp(temp, target)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.util.zip.ZipException) {
            // 损坏/非法 zip：归因到源文件而非临时目录（否则用户看到的是「读写失败：.import_tmp」）
            RtpImportRejection.IoFailed(sourceName)
        } catch (_: Throwable) {
            // 磁盘满、权限不足、源不可读：
            // 都按类型化失败返回（本方法是 core 门面，调用方只按返回值分支）
            RtpImportRejection.IoFailed(created?.name ?: IMPORT_TEMP_DIR)
        } finally {
            created?.let { unregisterInFlightImport(gameType, it) }
            created?.deleteRecursively()
        }
    }

    /** 写入期间的空间检查器：预检一次，之后按已写入字节间隔复查剩余空间。 */
    internal class ImportSpaceGuard(
        private val plannedBytes: Long,
        private val availableBytes: (File) -> Long?,
        private val checkIntervalBytes: Long = SPACE_CHECK_INTERVAL_BYTES,
    ) {
        private var writtenBytes = 0L
        private var nextCheckAt = checkIntervalBytes.coerceAtLeast(1L)

        fun checkBeforeWrite(dir: File): RtpImportRejection? {
            if (plannedBytes <= 0L) return null
            val available = availableBytes(dir) ?: return null
            return if (available < plannedBytes) {
                RtpImportRejection.InsufficientSpace(plannedBytes, available)
            } else {
                null
            }
        }

        fun onBytesWritten(count: Long, dir: File): RtpImportRejection? {
            if (count <= 0L) return null
            writtenBytes += count
            if (writtenBytes < nextCheckAt) return null
            nextCheckAt = writtenBytes + checkIntervalBytes.coerceAtLeast(1L)
            val available = availableBytes(dir) ?: return null
            val remaining = if (plannedBytes > 0L) {
                (plannedBytes - writtenBytes).coerceAtLeast(1L)
            } else {
                1L
            }
            return if (available < remaining) {
                RtpImportRejection.InsufficientSpace(remaining, available)
            } else {
                null
            }
        }
    }

    /**
     * 临时目录 → `app` 的提交段（zip 与目录导入共用）。
     *
     * 两个导入路径的失败分支必须一致：拍平、替换与「导入后仍为空」的判定都在这里，
     * 否则两条路径会给出不同的失败原因。
     *
     * 替换采用**备份式** + **提交标记**：
     *  - 旧目录先改名成 `.import_backup`，新内容顶上后再删备份，失败即回滚；
     *  - `.importing` 标记在「旧目录已移开、新内容落位」前写盘、成功收尾才删除——
     *    存在即表示 target 不可信（可能只拷了一半），[recoverPendingImport] 据此
     *    恢复，而不是让 [isRtpImported] 误报「已导入」却缺素材；
     *  - **旧目录不能改名时直接放弃本次替换，绝不删旧数据**：删除后若安装又失败，
     *    旧 RTP 没有备份可回滚，将永久丢失；
     *  - 回滚时半成品**删不掉也必须中止**（保留「标记 + 备份」现场）：删掉标记继续走
     *    的话，下次恢复会把「非空 target + 备份」判成「已成功替换的残留」而删掉旧数据。
     *
     * 标记的落盘顺序（先改名、后写标记）是刻意的：标记 + 无备份 ⇔ 首次导入，恢复逻辑
     * 据此可安全清除半成品 target；若反过来先写标记再改名，在两步之间被杀会留下
     * 「标记 + 无备份 + 完整旧数据」——恢复逻辑无法把它与首次导入的半成品区分，
     * 会把完整旧数据当半成品删掉。先改名后写标记的窗口（备份 + 无标记 + 无 target）
     * 由任何先走 [recoverPendingImport] 的写入者归位（含启动路径，见
     * `MkxpLaunchPreparation` 与内置 mkxp-z 启动准备）。
     *
     * 先前的「先删旧目录再铺新内容」有两个后果——`copyRecursively` 中途失败会留下半成品
     * 目录，而 [isRtpImported] 只看目录非空，下次会显示「已导入」却缺素材；删除与替换之间
     * 被杀则旧 RTP 直接丢失。
     */
    internal fun commitImportTemp(
        temp: File,
        target: File,
        delete: (File) -> Boolean = { it.deleteRecursively() },
    ): RtpImportRejection? = synchronized(importLock) {
        flattenSingleRoot(temp)
        // 「无内容」在建目录前判定：空目录/空 zip 复制过去也只会得到空 app 目录，
        // 用户看到「导入成功」却没有任何素材。listFiles() 为 null 是 IO 错误而非空目录，
        // 按 IoFailed 上报（报成「没有内容」会把排查引到错误方向）
        val children = temp.listFiles() ?: return@synchronized RtpImportRejection.IoFailed(temp.name)
        if (children.isEmpty()) return@synchronized RtpImportRejection.EmptyArchive

        val parent = target.parentFile ?: return@synchronized RtpImportRejection.IoFailed(target.name)
        val backup = File(parent, IMPORT_BACKUP_DIR)
        val marker = File(parent, IMPORT_MARKER_FILE)
        // 上一次替换未正常收尾的现场（含半成品 target）先归位；收拾不了直接放弃本次替换
        if (!recoverPendingImport(target, delete)) {
            return@synchronized RtpImportRejection.IoFailed(target.name)
        }

        var hadTarget = false
        if (target.exists()) {
            if (!target.renameTo(backup)) {
                // 旧目录不能改名：**不删旧数据**。删除后若安装又失败，旧 RTP 将没有备份
                // 可回滚而永久丢失，直接放弃本次替换（旧数据保持原样）
                return@synchronized RtpImportRejection.IoFailed(target.name)
            }
            hadTarget = true
        }
        // 旧数据已移开（或本就无旧数据）后才置提交标记（次序说明见函数 KDoc）。
        // 置位失败回滚 rename 并放弃。
        if (!marker.createNewFile()) {
            if (hadTarget) runCatching { backup.renameTo(target) }
            return@synchronized RtpImportRejection.IoFailed(marker.name)
        }

        // `copyRecursively` 默认 onError 是**抛出**而非返回 false：中途 IO 失败会跳过下面
        // 整个回滚块（半成品 target + 标记 + 备份留在盘上，只能等下次 recover 归位），
        // 并把错误归因成「读写失败：.import_tmp」。这里把异常收敛成 installed=false，
        // 让本次调用就走完整回滚（清半成品 → 删标记 → 回滚备份）。
        // 不用 onError = TERMINATE：`copyRecursively` 在 TERMINATE 下的返回值不保证为
        // false（走查中断时仍可能返回 true），会把不完整安装当成成功提交。
        val installed = temp.renameTo(target) ||
            runCatching { temp.copyRecursively(target, overwrite = true) }
                // 用户侧只看到类型化「读写失败」，磁盘满 / 权限不足 / 目录被删无法区分：
                // 留日志（含异常）才能归因，且不为返回协议引入新分支
                .onFailure { Log.w(TAG, "rtp commit copy failed: ${target.absolutePath}", it) }
                .getOrDefault(false)
        if (!installed || target.listFiles()?.isNotEmpty() != true) {
            // 回滚：清掉半成品、删标记，把旧目录放回去。
            // 顺序很关键——标记必须先删：若先放回旧数据却留下标记，下次恢复会把
            // 「放回的旧数据」误当成首次导入半成品而删掉。
            // 半成品删不掉则保持「标记 + 备份」现场（旧数据仍在备份），由下次恢复重试。
            if (target.exists() && !delete(target)) {
                return@synchronized RtpImportRejection.IoFailed(target.name)
            }
            if (!marker.delete()) {
                return@synchronized RtpImportRejection.IoFailed(target.name)
            }
            if (hadTarget && backup.exists() && !backup.renameTo(target)) {
                return@synchronized RtpImportRejection.IoFailed(target.name)
            }
            return@synchronized if (installed) {
                RtpImportRejection.EmptyArchive
            } else {
                RtpImportRejection.IoFailed(target.name)
            }
        }
        // 成功：先删提交标记（提交点）再删备份。标记删不掉 = 无法确认提交（下次恢复会把
        // 新 target 回滚到旧数据），按失败处理；旧数据仍在备份，不丢。
        if (!marker.delete()) {
            return@synchronized RtpImportRejection.IoFailed(target.name)
        }
        // 备份清理失败不阻塞本次成功，但会占住 .import_backup 固定路径（下次导入的
        // target.renameTo(backup) 会因目标已存在而失败 → 导入持续失败）：改名让位，
        // 陈旧的孤儿备份留作磁盘残留即可，不再挡路。
        if (backup.exists() && !backup.deleteRecursively()) {
            runCatching {
                backup.renameTo(File(parent, "$IMPORT_BACKUP_DIR.${System.currentTimeMillis()}"))
            }
        }
        null
    }

    /**
     * 导入自定义字体到应用私有目录 `files/mkxp_fonts/imported`，返回绝对路径；
     * 扩展名非法或 IO 失败返回 null。
     *
     * 每次导入均使用唯一文件；64MiB 实际字节上限、签名/平台字体解析验证后才发布路径。
     * 同名导入不会覆盖其它游戏仍引用的字体。旧 `JoiPlay/fonts` 路径仅保留只读兼容。
     */
    fun importCustomFont(context: Context, uri: Uri): String? {
        return try {
            val displayName = runCatching {
                context.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment
            val name = (displayName ?: "font.ttf").substringAfterLast('/').substringAfterLast('\\')
            if (FONT_EXTENSIONS.none { name.lowercase(Locale.ROOT).endsWith(it) }) return null
            // New imports stay in app-private storage so abandoning a draft never
            // leaves unreferenced files in the legacy shared JoiPlay/fonts folder.
            // Legacy paths under JoiPlay/fonts remain readable for existing settings.
            val dir = importedFontDir(context)
            if (!dir.isDirectory && !dir.mkdirs()) return null
            if (dir.canonicalFile != dir.absoluteFile) return null
            com.tyranor.next.core.settings.ImmutableFontImport.import(
                directory = dir, displayName = name,
                input = { context.contentResolver.openInputStream(uri) },
                validate = { android.graphics.Typeface.createFromFile(it) != null },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 把字体源写入同目录 staging 文件；**实际写入 0 字节视为失败**（删除半成品并返回 false）。
     *
     * 不能用 `copyTo(...) != null` 判定：`copyTo` 返回 `Long`（字节数），非空判定恒真。
     * 于是 0 字节源（或第三方 SAF provider 的短读）会被 rename 成目标名，**原子地覆盖掉
     * 用户已导入的可用字体**，而函数注释承诺的「失败时旧字体保持原样」并不成立。
     */
    internal fun copyFontToStaging(input: InputStream, staging: File): Boolean {
        val written = staging.outputStream().use { output -> input.copyTo(output) }
        if (written <= 0L) {
            runCatching { staging.delete() }
            return false
        }
        return true
    }

    fun isCustomFontPresent(path: String): Boolean =
        path.isNotBlank() && File(path).exists()

    fun customFontFileName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\')

    /** 应用私有导入字体目录：`<filesDir>/mkxp_fonts/imported`。 */
    fun importedFontDir(context: Context): File {
        val app = context.applicationContext ?: context
        return importedFontDirAt(app.filesDir)
    }

    /** [importedFontDir] 的可测重载：以 [filesDir] 为应用私有文件根。 */
    internal fun importedFontDirAt(filesDir: File): File =
        File(File(filesDir, FONT_ROOT_DIR), FONT_IMPORTED_DIR)

    /** 规范化字体路径（用于引用比对）；空白返回 null，规范化失败回退到统一斜杠的原样字符串。 */
    internal fun canonicalFontPath(path: String): String? {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { File(trimmed).canonicalPath }.getOrElse { trimmed.replace('\\', '/') }
    }

    /**
     * 清理 [importedDir] 中不再被引用的孤儿字体文件（纯文件操作，不读设置、不抛异常）。
     *
     * 只删除目录的直接子普通文件；子目录与符号链接指向目录外的条目跳过。
     * [keepPaths] 按规范化路径比较，支持绝对路径或分隔符不同的写法。
     *
     * @param staleBefore 只删除最后修改时间严格早于该时刻的文件；默认 [Long.MAX_VALUE] 清理全部未引用文件
     * @return 实际删除的文件数
     */
    fun pruneImportedFonts(
        importedDir: File,
        keepPaths: Collection<String>,
        staleBefore: Long = Long.MAX_VALUE,
    ): Int {
        val dirCanonical = canonicalFileOrNull(importedDir) ?: return 0
        if (!runCatching { dirCanonical.isDirectory }.getOrDefault(false)) return 0
        val dirPath = dirCanonical.path
        val keep = keepPaths.mapNotNullTo(HashSet(), ::canonicalFontPath)
        val children = runCatching { dirCanonical.listFiles() }.getOrNull() ?: return 0
        var deleted = 0
        for (child in children) {
            if (!runCatching { child.isFile }.getOrDefault(false)) continue
            val canonical = canonicalFileOrNull(child) ?: continue
            if (canonical.parentFile?.path != dirPath) continue
            if (canonical.path in keep) continue
            if (child.lastModified() >= staleBefore) continue
            if (runCatching { child.delete() }.getOrDefault(false)) deleted++
        }
        return deleted
    }

    /**
     * 删除一个已知不再使用的私有导入字体文件（仅当它位于 [importedDir] 内且不在 [references] 中）。
     * 不抛异常；返回是否实际删除。
     */
    fun deleteUnreferencedImportedFont(
        importedDir: File,
        path: String,
        references: Set<String>,
    ): Boolean {
        val canonical = canonicalFontPath(path) ?: return false
        val keep = references.mapNotNullTo(HashSet(), ::canonicalFontPath)
        if (canonical in keep) return false
        val dirCanonical = canonicalFileOrNull(importedDir) ?: return false
        val file = File(canonical)
        if (file.parentFile?.path != dirCanonical.path) return false
        if (!runCatching { file.isFile }.getOrDefault(false)) return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    private fun canonicalFileOrNull(file: File): File? =
        runCatching { file.canonicalFile }.getOrNull()

    /**
     * 收集已持久化设置中仍被引用的字体路径（规范化路径集合），供私有导入字体孤儿清理使用。
     *
     * 读取全局 `mkxp_custom_font`（缺失时回落旧 `rpg_custom_font`），以及单游戏覆盖同步镜像
     * `tyranor_game_overrides` 中各游戏的 `mkxp_custom_font` / 旧 `rpg_custom_font`（含档案键）。
     * 不逐行读 DB：镜像与 DB 双写且启动同步以镜像为准，镜像键集即全部覆盖；
     * 任意镜像条目无法解析或读取失败时返回 null，调用方必须跳过清理（宁可不删，绝不误删）。
     */
    fun referencedImportedFontPaths(
        context: Context,
        extraPaths: Collection<String> = emptyList(),
    ): Set<String>? {
        val app = context.applicationContext ?: context
        val raw = mutableListOf<String>()
        raw += extraPaths
        val appPrefs = runCatching {
            app.getSharedPreferences(EnginePrefs.APP_PREFS, Context.MODE_PRIVATE)
        }.getOrNull() ?: return null
        // 与 loadMkxp 同口径：新键存在时以新键为准（空串=默认字体，不回落旧键）；缺失时才读旧 rpg 键。
        val globalKey = if (appPrefs.contains(EngineSettingsStore.KEY_MKXP_CUSTOM_FONT)) {
            EngineSettingsStore.KEY_MKXP_CUSTOM_FONT
        } else {
            EngineSettingsStore.KEY_RPG_CUSTOM_FONT
        }
        runCatching { appPrefs.getString(globalKey, null) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { raw += it }
        val overridesPrefs = runCatching {
            app.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, Context.MODE_PRIVATE)
        }.getOrNull() ?: return null
        val overrides = runCatching { overridesPrefs.all }.getOrNull() ?: return null
        for ((_, value) in overrides) {
            if (value !is String || value.isBlank()) continue
            val json = runCatching { JSONObject(value) }.getOrNull() ?: return null
            for (key in PER_GAME_FONT_SETTING_KEYS) {
                if (!json.has(key) || json.isNull(key)) continue
                val path = json.opt(key) as? String ?: continue
                if (path.isNotBlank()) raw += path
            }
        }
        return raw.mapNotNullTo(LinkedHashSet(), ::canonicalFontPath)
    }

    /**
     * 以当前已持久化引用为准清理私有导入字体：
     * 删除 [candidatePaths] 中不再被引用的文件，并按 [staleBefore] 清理目录中更早的未引用孤儿。
     * 读取全部引用失败时不做任何删除并返回 0。
     */
    fun cleanupImportedFonts(
        context: Context,
        candidatePaths: Collection<String> = emptyList(),
        extraKeepPaths: Collection<String> = emptyList(),
        staleBefore: Long = System.currentTimeMillis() - STALE_IMPORTED_FONT_AGE_MS,
    ): Int {
        val app = context.applicationContext ?: context
        val references = referencedImportedFontPaths(app, extraKeepPaths) ?: return 0
        val dir = importedFontDir(app)
        var deleted = 0
        for (candidate in candidatePaths) {
            if (deleteUnreferencedImportedFont(dir, candidate, references)) deleted++
        }
        deleted += pruneImportedFonts(dir, references, staleBefore)
        return deleted
    }

    /**
     * 设置保存/放弃后的清理入口：先等待单游戏覆盖写队列排空（DB 落库完成），
     * 再清理候选旧字体与陈旧孤儿。由调用方在协程中调用。
     */
    suspend fun cleanupImportedFontsAfterSave(
        context: Context,
        candidatePaths: Collection<String> = emptyList(),
        extraKeepPaths: Collection<String> = emptyList(),
        staleBefore: Long = System.currentTimeMillis() - STALE_IMPORTED_FONT_AGE_MS,
    ): Int = withContext(Dispatchers.IO) {
        try {
            GameLibraryRepository.awaitPendingWrites()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // 队列等待失败不阻断清理；引用读取失败时 cleanupImportedFonts 会保守跳过。
        }
        cleanupImportedFonts(context, candidatePaths, extraKeepPaths, staleBefore)
    }

    /**
     * 后台安排一次私有导入字体清理（不阻塞调用方，页面销毁或协程取消后仍会执行）。
     *
     * 清理读取执行时刻的已持久化引用：刚保存的新字体不会被删除；
     * [candidatePaths] 用于立即回收本次放弃/替换的导入文件，其余未引用文件按 24 小时宽限清理。
     */
    fun scheduleImportedFontCleanup(
        context: Context,
        candidatePaths: Collection<String> = emptyList(),
        extraKeepPaths: Collection<String> = emptyList(),
    ) {
        val app = context.applicationContext ?: context
        val candidates = candidatePaths.filter { it.isNotBlank() }
        val keep = extraKeepPaths.filter { it.isNotBlank() }
        fontCleanupScope.launch {
            try {
                cleanupImportedFontsAfterSave(app, candidates, keep)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // 清理失败不影响设置结果，留待下次清理或陈旧扫描重试。
            }
        }
    }

    /**
     * 分类自定义字体设置的来源。旧共享路径（`JoiPlay/fonts`）标为历史路径用户导入；
     * 空值表示未选择用户字体（使用随包/引擎默认字体）。
     */
    fun fontSource(setting: String): MkxpFontSource {
        val value = setting.trim()
        if (value.isEmpty()) return MkxpFontSource.BundledOpenSource
        val normalized = value.replace('\\', '/')
        // New imports land in app-private files/mkxp_fonts/imported; only paths
        // under the shared legacy JoiPlay/fonts directory are labelled legacy.
        val legacyPath = normalized.startsWith("/sdcard/$FONT_PARENT/") ||
            normalized.startsWith("/storage/emulated/0/$FONT_PARENT/") ||
            normalized.startsWith("/storage/emulated/")
                && normalized.contains("/$FONT_PARENT/")
        val privateImport = normalized.contains("/mkxp_fonts/imported/")
        return MkxpFontSource.UserImport(legacyPath && !privateImport)
    }

    /** 导入字体后写入的默认标签（供 UI 展示，不包含本地化文案）。 */
    fun fontSourceLabelKey(source: MkxpFontSource): String = when (source) {
        is MkxpFontSource.UserImport -> "user_import"
        MkxpFontSource.BundledOpenSource -> "bundled_open_source"
        MkxpFontSource.DefaultFont -> "default"
    }

    /** 当前目标文件系统的可用字节数（StatFs）；无法获取时返回 null。 */
    internal fun statFsAvailableBytes(dir: File): Long? = runCatching {
        var target = dir
        while (!target.exists() && target.parentFile != null) target = target.parentFile!!
        StatFs(target.absolutePath).availableBytes
    }.getOrNull()

    private fun safeMultiply(value: Long, factor: Long): Long =
        if (value <= 0L) 0L else if (value > Long.MAX_VALUE / factor) Long.MAX_VALUE else value * factor

    /** ZIP 未压缩总量的估算结果。 */
    internal sealed interface ZipSizeEstimate {
        /** 已从中央目录算出未压缩总量（已校验条目数/单条目/总量上限）。 */
        data class Known(val totalUncompressedBytes: Long) : ZipSizeEstimate

        /** 估算阶段即可确定的类型化拒绝（超上限等）。 */
        data class Rejected(val rejection: RtpImportRejection) : ZipSizeEstimate

        /** 无法读取中央目录（流式/损坏/无大小），调用方回退到压缩包大小估算。 */
        data object Unavailable : ZipSizeEstimate
    }

    /**
     * 从 URI 估算 ZIP 未压缩总量：优先经 `openFileDescriptor` + `FileInputStream` 读中央目录；
     * 不可 seek 时回退到 [ZipSizeEstimate.Unavailable]（由调用方按压缩包大小保守估算）。
     * 同时返回压缩包自身大小（用于回退估算）。
     */
    private fun estimateZipFromUri(context: Context, uri: Uri): Pair<Long?, ZipSizeEstimate> {
        var compressedSize: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) compressedSize = c.getLong(0)
            }
        }
        val seeked = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.let { pfd ->
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { fis ->
                    val len = pfd.statSize
                    if (len > 0) compressedSize = len
                    val channel = fis.channel
                    if (channel.size() <= 0L) return@use null
                    estimateZipFromChannel(
                        channel,
                        MAX_ZIP_ENTRIES,
                        MAX_ENTRY_UNCOMPRESSED_BYTES,
                        MAX_TOTAL_UNCOMPRESSED_BYTES,
                    )
                }
            }
        }.getOrNull()
        return compressedSize to (seeked ?: ZipSizeEstimate.Unavailable)
    }

    /**
     * 从可 seek 的通道读 ZIP 中央目录，统计未压缩总量（仅用于空间预检）。
     * 结构异常、EOCD/CEN 缺失、ZIP64 标记、条目数/单条目/总量超限分别给出结果。
     */
    internal fun estimateZipFromChannel(
        channel: FileChannel,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_UNCOMPRESSED_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
    ): ZipSizeEstimate {
        return try {
            val length = channel.size()
            if (length < ZIP_EOCD_SIZE) return ZipSizeEstimate.Unavailable
            val tailSize = minOf(length, ZIP_EOCD_SCAN_BYTES.toLong()).toInt()
            val tail = ByteArray(tailSize)
            readFullyAt(channel, length - tailSize, tail)
            var eocd = -1
            var pos = tailSize - ZIP_EOCD_SIZE
            while (pos >= 0) {
                if (readIntLE(tail, pos) == ZIP_EOCD_SIGNATURE) {
                    val commentSize = readShortLE(tail, pos + 20)
                    if (pos + ZIP_EOCD_SIZE + commentSize == tailSize) {
                        eocd = pos
                        break
                    }
                }
                pos--
            }
            if (eocd < 0) return ZipSizeEstimate.Unavailable
            val diskNumber = readShortLE(tail, eocd + 4)
            val cenDisk = readShortLE(tail, eocd + 6)
            val diskEntries = readShortLE(tail, eocd + 8)
            val entryCount = readShortLE(tail, eocd + 10)
            val cenSize = readIntLE(tail, eocd + 12).toLong() and 0xFFFFFFFFL
            val cenOffset = readIntLE(tail, eocd + 16).toLong() and 0xFFFFFFFFL
            if (diskNumber != 0 || cenDisk != 0 || diskEntries != entryCount) return ZipSizeEstimate.Unavailable
            if (entryCount == ZIP16_SENTINEL || cenSize == ZIP32_SENTINEL || cenOffset == ZIP32_SENTINEL) {
                return ZipSizeEstimate.Unavailable
            }
            if (entryCount > maxEntries) {
                return ZipSizeEstimate.Rejected(RtpImportRejection.EntryCountExceeded(entryCount, maxEntries))
            }
            if (entryCount == 0) return ZipSizeEstimate.Known(0L)
            if (cenSize <= 0L || cenSize > 64L * 1024L * 1024L) return ZipSizeEstimate.Unavailable
            val eocdFilePos = length - tailSize + eocd
            val delta = eocdFilePos - cenSize - cenOffset
            val cenStart = cenOffset + delta
            if (delta < 0 || cenStart < 0 || cenStart + cenSize > length) return ZipSizeEstimate.Unavailable
            val cen = ByteArray(cenSize.toInt())
            readFullyAt(channel, cenStart, cen)
            var offset = 0
            var total = 0L
            var count = 0
            while (count < entryCount) {
                if (offset + ZIP_CEN_HEADER_SIZE > cen.size) return ZipSizeEstimate.Unavailable
                if (readIntLE(cen, offset) != ZIP_CEN_SIGNATURE) return ZipSizeEstimate.Unavailable
                val uncompressed = readIntLE(cen, offset + 24).toLong() and 0xFFFFFFFFL
                val nameLen = readShortLE(cen, offset + 28)
                val extraLen = readShortLE(cen, offset + 30)
                val commentLen = readShortLE(cen, offset + 32)
                offset += ZIP_CEN_HEADER_SIZE + nameLen + extraLen + commentLen
                if (offset > cen.size) return ZipSizeEstimate.Unavailable
                if (uncompressed == ZIP32_SENTINEL) return ZipSizeEstimate.Unavailable
                if (uncompressed > maxEntryBytes) {
                    return ZipSizeEstimate.Rejected(
                        RtpImportRejection.EntrySizeExceeded(uncompressed, maxEntryBytes),
                    )
                }
                total = safeAdd(total, uncompressed)
                if (total > maxTotalBytes) {
                    return ZipSizeEstimate.Rejected(RtpImportRejection.TotalSizeExceeded(total, maxTotalBytes))
                }
                count++
            }
            return ZipSizeEstimate.Known(total)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return ZipSizeEstimate.Unavailable
        }
    }

    private fun readFullyAt(channel: FileChannel, position: Long, buffer: ByteArray) {
        val bb = ByteBuffer.wrap(buffer)
        var pos = position
        while (bb.hasRemaining()) {
            val read = channel.read(bb, pos)
            if (read <= 0) throw java.io.EOFException()
            pos += read
        }
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readShortLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun safeAdd(first: Long, second: Long): Long =
        if (first > Long.MAX_VALUE - second) Long.MAX_VALUE else first + second

    /** 目录树估算累计结果（仅用于空间预检）。 */
    private class TreeEstimate {
        var entries: Int = 0
        var totalBytes: Long = 0L
        var rejection: RtpImportRejection? = null
    }

    /**
     * 递归估算 SAF 目录树的总字节数与条目数；超限时写入 [TreeEstimate.rejection]。
     * 列目录/查询失败时保守返回（不阻断导入，由复制阶段给出具体失败）。
     */
    private fun estimateDocumentTree(
        source: DocumentFile,
        maxEntries: Int,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
        out: TreeEstimate,
    ) {
        if (out.rejection != null) return
        val children = runCatching { source.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (out.rejection != null) return
            if (child.isDirectory) {
                estimateDocumentTree(child, maxEntries, maxEntryBytes, maxTotalBytes, out)
            } else {
                out.entries += 1
                if (out.entries > maxEntries) {
                    out.rejection = RtpImportRejection.EntryCountExceeded(out.entries, maxEntries)
                    return
                }
                val len = runCatching { child.length() }.getOrDefault(0L)
                if (len > maxEntryBytes) {
                    out.rejection = RtpImportRejection.EntrySizeExceeded(len, maxEntryBytes)
                    return
                }
                out.totalBytes = safeAdd(out.totalBytes, len.coerceAtLeast(0L))
                if (out.totalBytes > maxTotalBytes) {
                    out.rejection = RtpImportRejection.TotalSizeExceeded(out.totalBytes, maxTotalBytes)
                    return
                }
            }
        }
    }

    /**
     * ZIP 解压主体。与 [extractZip] 拆开是为了可单测：本函数只依赖输入流，
     * 不需要 Context/Uri；上限参数默认取生产常量，测试注入小值即可低成本覆盖边界。
     *
     * @return null = 成功；否则为拒绝原因（含 IO/目录创建失败）
     */
    internal fun extractZipStream(
        input: InputStream,
        dest: File,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_UNCOMPRESSED_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        spaceGuard: ImportSpaceGuard? = null,
    ): RtpImportRejection? {
        val tempRoot = dest.canonicalPath
        var entryCount = 0
        var totalBytes = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                // 先计数再判断跳过：__MACOSX/ 与 .DS_Store 也是条目，
                // 若跳过后才计数，构造大量此类条目即可绕过上限、持续消耗解析与 I/O
                entryCount += 1
                if (entryCount > maxEntries) {
                    return RtpImportRejection.EntryCountExceeded(entryCount, maxEntries)
                }
                // 声明大小检查对所有条目生效（含被过滤的）。流式 zip 的 entry.size 恒为 -1，
                // 故这里只是廉价的前置拒绝，真正的兜底是下面的有界读取。
                if (entry.size > maxEntryBytes) {
                    return RtpImportRejection.EntrySizeExceeded(entry.size, maxEntryBytes)
                }

                val name = entry.name.replace('\\', '/')
                val outFile = File(dest, name)
                val insideRoot = outFile.canonicalPath.startsWith(tempRoot + File.separator)
                val filtered = name.startsWith("__MACOSX/") || name.contains(".DS_Store")
                if (filtered || !insideRoot) {
                    // 跳过也必须**有界**读取：ZipInputStream 是顺序流，跳过条目必须读掉其数据，
                    // 而 closeEntry() 会把整条无界读完（DEFLATED 条目被完整解压）。
                    // 实测：255KB 的 zip（条目名 __MACOSX/big.bin、解压后 256MB）光
                    // closeEntry() 就耗时 586ms —— 被过滤条目因此是绕过字节上限的通道。
                    when (val drained = drainEntryBounded(zip, maxEntryBytes, maxTotalBytes, totalBytes)) {
                        is DrainResult.Drained -> totalBytes = drained.total
                        is DrainResult.EntryOver ->
                            return RtpImportRejection.EntrySizeExceeded(drained.bytes, maxEntryBytes)
                        is DrainResult.TotalOver ->
                            return RtpImportRejection.TotalSizeExceeded(drained.bytes, maxTotalBytes)
                    }
                    zip.closeEntry()
                    continue
                }

                if (entry.isDirectory) {
                    if (!outFile.exists() && !outFile.mkdirs()) {
                        return RtpImportRejection.DirectoryCreateFailed(outFile.name)
                    }
                } else {
                    outFile.parentFile?.let { parent ->
                        if (!parent.exists() && !parent.mkdirs()) {
                            return RtpImportRejection.DirectoryCreateFailed(parent.name)
                        }
                    }
                    // 上限与 NativePluginInstaller.unzipSafely 一致：用户挑选的 zip 也可能
                    // 是损坏或精心构造的（高压缩比），无界解压会写满共享存储。
                    // copyTo 不提供计数，故手工逐块读写并同时校验单条目与总量。
                    // 超限/IO 失败时删除半成品：被中止的条目会留下**截断文件**，
                    // 而导入失败后整个临时目录会被丢弃，残留文件只会误导排查；
                    // 若调用方复用了目标目录，截断文件还会被当成有效内容。
                    var written = false
                    try {
                        outFile.outputStream().use { output ->
                            val buffer = ByteArray(ZIP_BUFFER_SIZE)
                            var entryBytes = 0L
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                entryBytes += read
                                totalBytes += read
                                // 与排空路径同类判定：这里此前只返回 false 不带原因，
                                // 用户拿到的是一句无信息量的「导入失败」
                                if (entryBytes > maxEntryBytes) {
                                    return RtpImportRejection.EntrySizeExceeded(entryBytes, maxEntryBytes)
                                }
                                if (totalBytes > maxTotalBytes) {
                                    return RtpImportRejection.TotalSizeExceeded(totalBytes, maxTotalBytes)
                                }
                                output.write(buffer, 0, read)
                                spaceGuard?.onBytesWritten(read.toLong(), dest)?.let { return it }
                            }
                        }
                        written = true
                    } catch (_: Throwable) {
                        return RtpImportRejection.IoFailed(outFile.name)
                    } finally {
                        if (!written) {
                            runCatching { outFile.delete() }
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return if (dest.listFiles()?.isNotEmpty() == true) null else RtpImportRejection.EmptyArchive
    }

    /** 有界排空的结果：成功给出新的累计值，超限给出**区分类型**的拒绝原因。 */
    private sealed interface DrainResult {
        data class Drained(val total: Long) : DrainResult

        /** 单条目超限（[bytes] 为该条目实际解压量）。 */
        data class EntryOver(val bytes: Long) : DrainResult

        /** 累计超限（[bytes] 为触发时的实际累计值）。 */
        data class TotalOver(val bytes: Long) : DrainResult
    }

    /**
     * 有界排空当前条目的剩余数据并计入累计字节。
     *
     * 与解压写入路径共用同一对上限，确保被过滤/越界的条目不能成为绕过字节上限的通道。
     * 两类超限分别上报：合并成一个错误码会产出「0 B 超过 1 MiB」这类自相矛盾的提示
     * （单条目超限时，进入该条目之前的累计值可能远小于上限）。
     */
    private fun drainEntryBounded(
        zip: ZipInputStream,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
        runningTotal: Long,
    ): DrainResult {
        val buffer = ByteArray(ZIP_BUFFER_SIZE)
        var entryBytes = 0L
        var total = runningTotal
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            entryBytes += read
            total += read
            if (entryBytes > maxEntryBytes) return DrainResult.EntryOver(entryBytes)
            if (total > maxTotalBytes) return DrainResult.TotalOver(total)
        }
        return DrainResult.Drained(total)
    }

    /** 递归复制的累计计数（跨递归层共享）。 */
    private class CopyCounters(var entries: Int = 0, var totalBytes: Long = 0L)

    /**
     * 递归复制 SAF 目录树；失败给出类型化原因（null = 成功）。
     *
     * 与 zip 路径共用同一组上限（条目数 / 单文件 / 累计字节，见 [extractZipStream]）：
     * 目录树同样可能被构造得巨大（SAF 树没有压缩比问题，但条目数与总量仍可无界），
     * 无上限复制会写满共享存储。
     */
    private fun copyDocumentTree(
        context: Context,
        source: DocumentFile,
        dest: File,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_UNCOMPRESSED_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        counters: CopyCounters = CopyCounters(),
        spaceGuard: ImportSpaceGuard? = null,
    ): RtpImportRejection? {
        val destRoot = runCatching { dest.canonicalPath }.getOrNull() ?: dest.absolutePath
        for (child in source.listFiles()) {
            val name = child.name ?: continue
            // 与 zip 路径同一套包含校验：`DocumentFile.name` 完全由 DocumentsProvider 提供，
            // 恶意 provider 可以返回 `../x`、`a/b` 或绝对路径，直接拼 `File(dest, name)`
            // 会借本应用的 MANAGE_EXTERNAL_STORAGE 在共享存储任意位置创建/截断文件
            // （Zip Slip 的 SAF 版本）。不安全的名字直接跳过，不中止整次导入。
            val childFile = safeChild(dest, destRoot, name) ?: continue
            if (child.isDirectory) {
                if (!childFile.exists() && !childFile.mkdirs()) {
                    return RtpImportRejection.DirectoryCreateFailed(name)
                }
                copyDocumentTree(context, child, childFile, maxEntries, maxEntryBytes, maxTotalBytes, counters, spaceGuard)
                    ?.let { return it }
            } else {
                // 条目数先计数再复制：构造海量小文件同样能拖垮导入
                counters.entries += 1
                if (counters.entries > maxEntries) {
                    return RtpImportRejection.EntryCountExceeded(counters.entries, maxEntries)
                }
                val target = childFile
                // 上限超限走类型化原因；openInputStream 为 null / 拷贝抛异常归为 IoFailed。
                // 半成品文件必须删掉：调用方会把整个临时目录丢弃，但若将来复用，
                // 截断文件会被当成有效素材。
                var limitRejection: RtpImportRejection? = null
                val copied = runCatching {
                    val input = context.contentResolver.openInputStream(child.uri)
                    if (input == null) {
                        false
                    } else {
                        input.use { src ->
                            target.outputStream().use { dst ->
                                limitRejection = copyFileBounded(
                                    src, dst, maxEntryBytes, maxTotalBytes, counters, spaceGuard, dest,
                                )
                            }
                        }
                        limitRejection == null
                    }
                }.onFailure { Log.w(TAG, "rtp tree copy failed: ${child.uri}", it) }
                    .getOrDefault(false)
                if (!copied) {
                    runCatching { target.delete() }
                    return limitRejection ?: RtpImportRejection.IoFailed(name)
                }
            }
        }
        return null
    }

    /**
     * 把 provider 给的条目名安全地落到 [dest] 之下；不安全返回 null（调用方跳过该条目）。
     *
     * 拒绝三类名字：空串、含路径分隔符（`/` `\`）、以及规范化后不在 [destRoot] 之内
     * （`..`、绝对路径、符号链接绕行）。与 zip 条目共用同一判定口径。
     */
    private fun safeChild(dest: File, destRoot: String, name: String): File? {
        if (name.isBlank()) return null
        if (name.contains('/') || name.contains('\\')) return null
        if (name == "." || name == "..") return null
        val file = File(dest, name)
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return null
        return if (canonical.startsWith(destRoot + File.separator)) file else null
    }

    /**
     * 有界拷贝单个文件：逐块读写并同时校验单文件与累计总量（与 zip 路径共用上限）。
     *
     * @return null = 成功；否则为超限拒绝原因
     */
    private fun copyFileBounded(
        input: InputStream,
        output: java.io.OutputStream,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
        counters: CopyCounters,
        spaceGuard: ImportSpaceGuard? = null,
        spaceDir: File? = null,
    ): RtpImportRejection? {
        val buffer = ByteArray(ZIP_BUFFER_SIZE)
        var fileBytes = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            fileBytes += read
            counters.totalBytes += read
            if (fileBytes > maxEntryBytes) {
                return RtpImportRejection.EntrySizeExceeded(fileBytes, maxEntryBytes)
            }
            if (counters.totalBytes > maxTotalBytes) {
                return RtpImportRejection.TotalSizeExceeded(counters.totalBytes, maxTotalBytes)
            }
            output.write(buffer, 0, read)
            if (spaceGuard != null && spaceDir != null) {
                spaceGuard.onBytesWritten(read.toLong(), spaceDir)?.let { return it }
            }
        }
        return null
    }

    /**
     * 若目录下仅有一个子目录且无文件，把该子目录内容上移一层：
     * 兼容官方 RTP 包 `RPGVXAce_RTP/Graphics/...` 这类多包一层根目录的结构。
     */
    private fun flattenSingleRoot(dir: File) {
        val children = dir.listFiles() ?: return
        if (children.size != 1 || !children[0].isDirectory) return
        val inner = children[0]
        val innerChildren = inner.listFiles() ?: return
        for (child in innerChildren) {
            if (!child.renameTo(File(dir, child.name))) {
                return
            }
        }
        inner.delete()
    }
}
