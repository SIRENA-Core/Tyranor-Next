package com.tyranor.next.core.game.playtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.tyranor.next.core.process.AppProcess
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 外置运行的游玩时长。
 *
 * 外置 APK 引擎、第三方 APK 运行时模块、外置模拟器、Winlator 与手动添加的安卓游戏把游戏交给别的应用后，
 * 本进程收不到对方的宿主生命周期，也就不存在内建引擎那种按 Activity 前后台写的检查点。这里按
 * 「交接出去 → 回到 Tyranor 或熄屏」的前台时段计时，结算进与内建宿主同一份游玩记录：
 *
 * 1. 启动成功、交给别的应用时（`EngineLauncher` 的成功分发点）写入一条待结算：游戏 URI、开机计数、
 *    本进程实例号、交接时刻的墙钟与 elapsedRealtime。记录写在 `shared_prefs`，进程被杀也不丢；
 * 2. 本进程真的退到后台（`ProcessLifecycleOwner.onStop`）时记下离开时刻——外置应用这一刻才盖到前台；
 * 3. 回到前台（`onStart`）或熄屏（`ACTION_SCREEN_OFF`）时结算：从离开时刻到此刻的前台时段按本地日拆分，
 *    写进与内建宿主同一张表。熄屏即结算，避免「玩完直接锁屏」后到下次打开 Tyranor 之间的其它亮屏时间被算进来。
 *
 * 结算记录 id 由离开时刻与游戏推导，同一次运行重复结算只会把同一条记录推到更大的累计值，不会翻倍。
 * 判定规则见 [decideHandoffSettlement]：进程被杀过（实例号不同）或设备重启过（开机计数 / elapsedRealtime
 * 基线失效）的待结算直接丢弃——宁可少记一次，也不把之后数小时普通使用算成游玩；落库失败的时长先累计，
 * 下次结算时一并补上并重新锚定离开时刻，避免反复重试把时长越滚越大。
 */
internal object ExternalSessionClock {
    private const val TAG = "ExternalSessionClock"
    private const val PREFS = "playtime_external_handoff"
    private const val KEY_URI = "uri"
    private const val KEY_ARM_WALL = "arm_wall"
    private const val KEY_ARM_ELAPSED = "arm_elapsed"
    private const val KEY_LEAVE_WALL = "leave_wall"
    private const val KEY_LEAVE_UPTIME = "leave_uptime"
    private const val KEY_ACCUMULATED = "accumulated"
    private const val KEY_BOOT = "boot"
    private const val KEY_INSTANCE = "instance"
    private const val BOOT_SETTING = "boot_count"

    /** 交接后多久内真的退到后台才算「外置应用接住了这次启动」（给冷启动慢的机器留余量）。 */
    private const val HANDOFF_WINDOW_MILLIS = 120_000L

    /** 本进程实例号：进程被杀后重启的新实例不认领旧交接（否则无法知道交接何时结束）。 */
    private val processInstance: String = UUID.randomUUID().toString()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 待结算的读写都在这把锁里：写入来自启动分发 / 应用生命周期，结算落库在 IO 线程。 */
    private val lock = Any()

    private var screenReceiver: BroadcastReceiver? = null

    /**
     * 主进程启动时安装熄屏广播：玩家合上手机多半是结束外置运行，此刻结算比等下次打开 Tyranor 准。
     * 重复调用是空操作；子进程不安装。
     */
    fun install(context: Context) {
        if (screenReceiver != null) return
        val app = context.applicationContext
        if (!AppProcess.isMain(app)) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) settle(context)
            }
        }
        try {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        } catch (failure: Exception) {
            Log.w(TAG, "Could not install external handoff screen receiver", failure)
        }
    }

    /** 启动成功、把游戏交给了别的应用：先结算上一次没结算的，再登记这一次。 */
    fun onHandoff(context: Context, gameUri: String) {
        if (gameUri.isBlank()) return
        try {
            val app = context.applicationContext
            if (!AppProcess.isMain(app)) return
            settle(app)
            val preferences = prefs(app)
            val armWall = System.currentTimeMillis()
            synchronized(lock) {
                preferences.edit()
                    .putString(KEY_URI, gameUri)
                    .putLong(KEY_ARM_WALL, armWall)
                    .putLong(KEY_ARM_ELAPSED, SystemClock.elapsedRealtime())
                    .putLong(KEY_LEAVE_WALL, 0L)
                    .putLong(KEY_LEAVE_UPTIME, 0L)
                    .putLong(KEY_ACCUMULATED, 0L)
                    .putInt(KEY_BOOT, bootCount(app))
                    .putString(KEY_INSTANCE, processInstance)
                    .commit()
            }
        } catch (failure: Exception) {
            Log.w(TAG, "Could not record external handoff", failure)
        }
    }

    /**
     * 本进程退到后台（`ProcessLifecycleOwner.onStop`）：外置应用此刻才真正盖到前台，从这一刻开始计时。
     * 交接后迟迟没有退后台，说明那次启动没接住（还停在启动器上），直接把待结算丢掉。
     */
    fun onLeaveForeground(context: Context) {
        try {
            val app = context.applicationContext
            if (!AppProcess.isMain(app)) return
            val preferences = prefs(app)
            synchronized(lock) {
                if (preferences.getString(KEY_URI, null).isNullOrBlank()) return
                if (preferences.getLong(KEY_LEAVE_UPTIME, 0L) > 0L) return
                val armElapsed = preferences.getLong(KEY_ARM_ELAPSED, 0L)
                val nowElapsed = SystemClock.elapsedRealtime()
                if (armElapsed <= 0L || nowElapsed - armElapsed > HANDOFF_WINDOW_MILLIS) {
                    // 过窗口才退说明启动没接住：不把之后这段普通使用时间算成外置运行
                    preferences.edit().clear().commit()
                    return
                }
                preferences.edit()
                    .putLong(KEY_LEAVE_WALL, System.currentTimeMillis())
                    .putLong(KEY_LEAVE_UPTIME, SystemClock.uptimeMillis())
                    .commit()
            }
        } catch (failure: Exception) {
            Log.w(TAG, "Could not mark external handoff leave time", failure)
        }
    }

    /** 回到前台或熄屏：把交接出去的时段结算进游玩库。 */
    fun settle(context: Context) {
        try {
            val app = context.applicationContext
            if (!AppProcess.isMain(app)) return
            val pending = readPending(app)
            if (pending == null) return
            val nowWall = System.currentTimeMillis()
            val nowUptime = SystemClock.uptimeMillis()
            val outcome = decideHandoffSettlement(
                pending = pending,
                processInstance = processInstance,
                nowWallMillis = nowWall,
                nowUptimeMillis = nowUptime,
                nowElapsedMillis = SystemClock.elapsedRealtime(),
                currentBoot = bootCount(app),
            )
            when (outcome) {
                HandoffSettlement.Drop -> clear(app, pending)
                is HandoffSettlement.Credit -> {
                    val recordId = "handoff-${pending.leaveWallMillis}-${pending.uri.hashCode()}"
                    scope.launch {
                        // 落库成功后才清待结算：中途被杀最多下次再写一次，recordId 幂等不会翻倍；先清后写则可能整段丢失
                        if (GamePlaytimeRepository.recordHandoff(
                                context = app,
                                recordId = recordId,
                                gameUri = pending.uri,
                                startedWallMillis = pending.leaveWallMillis,
                                durationMillis = outcome.durationMillis,
                            )
                        ) {
                            clear(app, pending)
                        } else {
                            deferFailedSettlement(app, pending)
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            Log.w(TAG, "Could not settle external playtime", failure)
        }
    }

    /**
     * 内建引擎启动：先结算并清掉外置待结算。上一次外置启动没接住（没退后台）的残留直接丢弃，
     * 真正交接过的则按规则结算——不能把之后的内建会话记到那个外置游戏名下，也尽量不丢已发生的时长。
     */
    fun onInternalLaunch(context: Context) {
        settle(context.applicationContext)
    }

    /**
     * 落库失败：保留待结算，把已算出的时长累计起来，并把离开时刻重锚到此刻。
     * 下一次结算只补「重锚之后」新增的部分，反复失败也不会把时长越滚越大（仍受单次上限约束）。
     */
    private fun deferFailedSettlement(app: Context, pending: HandoffPending) {
        try {
            synchronized(lock) {
                val preferences = prefs(app)
                val uri = preferences.getString(KEY_URI, null)
                val armWall = preferences.getLong(KEY_ARM_WALL, 0L)
                if (uri != pending.uri || armWall != pending.armWallMillis) return
                val measured = measureHandoffPlaytime(
                    handoffWallMillis = pending.leaveWallMillis,
                    handoffUptimeMillis = pending.leaveUptimeMillis,
                    nowWallMillis = System.currentTimeMillis(),
                    nowUptimeMillis = SystemClock.uptimeMillis(),
                )
                val accumulated = (pending.accumulatedMillis + measured)
                    .coerceAtMost(HANDOFF_PLAYTIME_CAP_MILLIS)
                preferences.edit()
                    .putLong(KEY_ACCUMULATED, accumulated)
                    .putLong(KEY_LEAVE_WALL, System.currentTimeMillis())
                    .putLong(KEY_LEAVE_UPTIME, SystemClock.uptimeMillis())
                    .commit()
            }
        } catch (failure: Exception) {
            Log.w(TAG, "Could not defer external playtime settlement", failure)
        }
    }

    private fun readPending(app: Context): HandoffPending? = synchronized(lock) {
        val preferences = prefs(app)
        val uri = preferences.getString(KEY_URI, null)?.takeIf(String::isNotBlank)
            ?: return@synchronized null
        HandoffPending(
            uri = uri,
            armWallMillis = preferences.getLong(KEY_ARM_WALL, 0L),
            armElapsedMillis = preferences.getLong(KEY_ARM_ELAPSED, 0L),
            leaveWallMillis = preferences.getLong(KEY_LEAVE_WALL, 0L),
            leaveUptimeMillis = preferences.getLong(KEY_LEAVE_UPTIME, 0L),
            accumulatedMillis = preferences.getLong(KEY_ACCUMULATED, 0L),
            boot = preferences.getInt(KEY_BOOT, -1),
            instance = preferences.getString(KEY_INSTANCE, null).orEmpty(),
        )
    }

    /** 清掉待结算；传了 [pending] 时只清仍是同一次登记的那份，避免清掉刚被新交接覆盖的记录。 */
    private fun clear(app: Context, pending: HandoffPending? = null) {
        synchronized(lock) {
            val preferences = prefs(app)
            if (pending != null) {
                val uri = preferences.getString(KEY_URI, null)
                val armWall = preferences.getLong(KEY_ARM_WALL, 0L)
                if (uri != pending.uri || armWall != pending.armWallMillis) return
            }
            if (!preferences.edit().clear().commit()) {
                Log.w(TAG, "Could not clear external handoff")
            }
        }
    }

    /** 开机计数：识别待结算记录是否跨了设备重启（elapsedRealtime 会归零，但两边都可能跨过一天以上）。 */
    private fun bootCount(context: Context): Int = try {
        Settings.Global.getInt(context.contentResolver, BOOT_SETTING, -1)
    } catch (_: Exception) {
        -1
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
