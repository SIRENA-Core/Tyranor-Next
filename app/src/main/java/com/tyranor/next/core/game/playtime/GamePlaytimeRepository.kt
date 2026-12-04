package com.tyranor.next.core.game.playtime

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.process.AppProcess
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Reads and imports playtime recorded by built-in engine host processes. */
object GamePlaytimeRepository {
    private const val TAG = "GamePlaytimeRepository"
    private const val ORDER_PREFS = "game_playtime_order"
    private const val KEY_LAST_SESSION_ORDER = "last_session_order"
    private val supportedEngines = setOf(
        EngineType.KIRIKIRI,
        EngineType.ONS,
        EngineType.TYRANO,
        EngineType.RPG_MV,
        EngineType.RPG_MZ,
        EngineType.VN,
        EngineType.WEB_OTHER,
        EngineType.ARTEMIS,
        EngineType.SIGLUS,
        EngineType.REALLIVE,
        EngineType.AVG32,
        EngineType.UK2,
        EngineType.FVP,
        EngineType.ETHORNELL,
        EngineType.CMVS,
        EngineType.SYSTEMNNN,
        EngineType.XSYS35,
        EngineType.XSYS4,
    )
    private val refreshMutex = Mutex()
    private val sessionOrderLock = Any()
    private var lastSessionOrderInProcess = 0L

    /**
     * 外置运行（把游戏交给别的应用）的引擎：本进程收不到宿主生命周期，时长由 [ExternalSessionClock]
     * 按「交接出去到回到 Tyranor / 熄屏」的前台时段结算。
     */
    private val handoffEngines = setOf(
        EngineType.RENPY,
        EngineType.RUFFLE,
        EngineType.RUNTIME_MODULE,
        EngineType.GODOT3,
        EngineType.GODOT4,
        EngineType.EASYRPG,
        EngineType.IMPACTO,
        EngineType.YURIS,
        EngineType.SHIINARIO,
        EngineType.RPGMAKER,
        EngineType.CATSYSTEM2,
        EngineType.ANDROID_APP,
        EngineType.PC,
        EngineType.PSP,
        EngineType.NINTENDO_SWITCH,
    )

    fun supports(engine: EngineType): Boolean = engine in supportedEngines

    /**
     * 这款引擎会不会有游玩时长：内建宿主看 [supports]（检查点），外置运行看交接计时。
     * 界面上判断「要不要显示时长」用这个，别再用 [supports]。
     */
    fun tracks(engine: EngineType): Boolean = supports(engine) || engine in handoffEngines

    /** Returns a persisted ordering key; wall-clock rollback cannot move a new session backwards. */
    internal fun nextSessionOrder(context: Context, wallStartedAtMillis: Long): Long = synchronized(sessionOrderLock) {
        val preferences = try {
            context.applicationContext.getSharedPreferences(ORDER_PREFS, Context.MODE_PRIVATE)
        } catch (failure: Exception) {
            Log.w(TAG, "Could not open playtime session order preferences", failure)
            null
        }
        val storedOrder = preferences?.let { prefs ->
            try {
                prefs.getLong(KEY_LAST_SESSION_ORDER, 0L)
            } catch (failure: Exception) {
                Log.w(TAG, "Could not read playtime session order", failure)
                0L
            }
        } ?: 0L
        val previous = maxOf(storedOrder, lastSessionOrderInProcess)
        val next = nextSessionOrder(wallStartedAtMillis, previous)
        lastSessionOrderInProcess = next
        if (preferences != null) {
            try {
                if (!preferences.edit().putLong(KEY_LAST_SESSION_ORDER, next).commit()) {
                    Log.w(TAG, "Could not persist playtime session order")
                }
            } catch (failure: Exception) {
                Log.w(TAG, "Could not persist playtime session order", failure)
            }
        }
        next
    }

    fun observe(context: Context, gameUri: String): Flow<GamePlaytimeStats> {
        if (gameUri.isBlank() || !AppProcess.isMain(context)) return flowOf(GamePlaytimeStats())
        return flow {
            val database = withContext(Dispatchers.IO) { GamePlaytimeDatabase.get(context) }
            emitAll(database.records().observeGame(gameUri).map { rows ->
                PlaytimeRecordLogic.statsFor(gameUri, rows.map { it.toSnapshot() })
            })
        }.catch { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            Log.w(TAG, "Could not observe playtime; reporting empty statistics", failure)
            emit(GamePlaytimeStats())
        }
    }

    fun observeHistory(context: Context, gameUri: String, zone: ZoneId): Flow<PlaytimeHistory> = flow {
        if (gameUri.isBlank() || !AppProcess.isMain(context)) {
            emit(PlaytimeHistory())
            return@flow
        }
        val database = withContext(Dispatchers.IO) { GamePlaytimeDatabase.get(context) }
        emitAll(database.records().observeGameWithDays(gameUri).map { rows ->
            val snapshots = rows.map { row ->
                row.record.toSnapshot().copy(
                    days = row.days.map { day -> PlaytimeDay(day.epochDay, day.durationMillis) },
                )
            }
            PlaytimeRecordLogic.historyFor(gameUri, snapshots, zone)
        }.flowOn(Dispatchers.Default))
    }.catch { failure ->
        if (failure is CancellationException || failure !is Exception) throw failure
        Log.w(TAG, "Could not observe playtime history; reporting empty history", failure)
        emit(PlaytimeHistory())
    }

    suspend fun refresh(context: Context) {
        try {
            if (!AppProcess.isMain(context)) return
            withContext(Dispatchers.IO) {
                refreshMutex.withLock {
                    val store = PlaytimeCheckpointStore(context.applicationContext.noBackupFilesDir)
                    val checkpoints = PlaytimeRecordLogic.merge(store.readAll())
                    if (checkpoints.isEmpty()) return@withLock
                    val database = GamePlaytimeDatabase.get(context)
                    database.withTransaction {
                        checkpoints.forEach { snapshot ->
                            database.records().merge(
                                PlaytimeRecordEntity(
                                    recordId = snapshot.recordId,
                                    sessionId = snapshot.sessionId,
                                    gameUri = snapshot.gameUri,
                                    durationMillis = snapshot.durationMillis,
                                    sessionOrderMillis = snapshot.sessionOrderMillis,
                                    wallStartedAtMillis = snapshot.wallStartedAtMillis,
                                    endedAtMillis = snapshot.endedAtMillis,
                                ),
                            )
                            for (day in snapshot.days) {
                                database.days().merge(
                                    PlaytimeDayEntity(
                                        recordId = snapshot.recordId,
                                        gameUri = snapshot.gameUri,
                                        epochDay = day.epochDay,
                                        durationMillis = day.millis,
                                    ),
                                )
                            }
                        }
                    }
                    checkpoints.filter(PlaytimeRecordSnapshot::closed)
                        .forEach { store.deleteClosed(it.recordId) }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Playtime is auxiliary: retain journal checkpoints and never fail app startup/foregrounding.
            Log.w(TAG, "Could not refresh playtime checkpoints", failure)
        }
    }

    /**
     * 写入一次外置交接的时长（[ExternalSessionClock] 在回到前台 / 熄屏时调用），返回是否落库成功。
     *
     * 与检查点共用同一张表：按本地日拆开的明细、累计时长与「最近一次」都走既有统计口径。
     * [recordId] 由离开时刻与游戏推导，重复结算同一次交接只会把同一条记录推到更大的累计值，不会翻倍。
     */
    internal suspend fun recordHandoff(
        context: Context,
        recordId: String,
        gameUri: String,
        startedWallMillis: Long,
        durationMillis: Long,
    ): Boolean {
        if (gameUri.isBlank() || durationMillis <= 0L) return false
        val app = context.applicationContext
        if (!AppProcess.isMain(app)) return false
        return withContext(Dispatchers.IO) {
            try {
                val endedWallMillis = startedWallMillis + durationMillis
                val days = splitPlaytimeByDay(endedWallMillis, durationMillis, ZoneId.systemDefault())
                // 排序键会写偏好文件，先在事务外算好，别在持着数据库写锁时做磁盘 IO
                val sessionOrder = nextSessionOrder(app, startedWallMillis)
                val database = GamePlaytimeDatabase.get(app)
                database.withTransaction {
                    database.records().merge(
                        PlaytimeRecordEntity(
                            recordId = recordId,
                            sessionId = recordId,
                            gameUri = gameUri,
                            durationMillis = durationMillis,
                            sessionOrderMillis = sessionOrder,
                            wallStartedAtMillis = startedWallMillis,
                            endedAtMillis = endedWallMillis,
                        ),
                    )
                    for (day in days) {
                        database.days().merge(
                            PlaytimeDayEntity(
                                recordId = recordId,
                                gameUri = gameUri,
                                epochDay = day.epochDay,
                                durationMillis = day.millis,
                            ),
                        )
                    }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Could not record external playtime", failure)
                false
            }
        }
    }

}
