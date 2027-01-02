package com.tyranor.next.core.game.playtime

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.storage.GameDataKeys
import com.tyranor.next.core.process.AppProcess
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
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

/** Aggregates playtime from built-in checkpoints and third-party runtime modules. */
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
        EngineType.SOFTPAL,
        EngineType.ETHORNELL,
        EngineType.CMVS,
        EngineType.CATSYSTEM2,
        EngineType.SYSTEMNNN,
        EngineType.XSYS35,
        EngineType.XSYS4,
        EngineType.MKXP_Z,
        EngineType.RPGMAKER,
    )
    private val refreshMutex = Mutex()
    private val sessionOrderLock = Any()
    private var lastSessionOrderInProcess = 0L

    fun supports(engine: EngineType): Boolean = engine in supportedEngines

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

    /** 记录表的 gameUri 列存的是数据键；多数游戏的键就是它的路径。 */
    private fun observeKey(context: Context, gameUri: String): Flow<String> =
        GameDataKeys.observe(context, gameUri).map { it.playtime }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(context: Context, gameUri: String): Flow<GamePlaytimeStats> {
        if (gameUri.isBlank() || !AppProcess.isMain(context)) return flowOf(GamePlaytimeStats())
        return observeKey(context, gameUri).flatMapLatest { key ->
            val database = withContext(Dispatchers.IO) { GamePlaytimeDatabase.get(context) }
            database.records().observeGame(key).map { rows ->
                PlaytimeRecordLogic.statsFor(key, rows.map { it.toSnapshot() })
            }
        }.catch { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            Log.w(TAG, "Could not observe playtime; reporting empty statistics", failure)
            emit(GamePlaytimeStats())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeHistory(context: Context, gameUri: String, zone: ZoneId): Flow<PlaytimeHistory> = flow {
        if (gameUri.isBlank() || !AppProcess.isMain(context)) {
            emit(PlaytimeHistory())
            return@flow
        }
        val database = withContext(Dispatchers.IO) { GamePlaytimeDatabase.get(context) }
        emitAll(observeKey(context, gameUri).flatMapLatest { key ->
            database.records().observeGameWithDays(key).map { rows ->
                val snapshots = rows.map { row ->
                    row.record.toSnapshot().copy(
                        days = row.days.map { day -> PlaytimeDay(day.epochDay, day.durationMillis) },
                    )
                }
                PlaytimeRecordLogic.historyFor(key, snapshots, zone)
            }
        }.flowOn(Dispatchers.Default))
    }.catch { failure ->
        if (failure is CancellationException || failure !is Exception) throw failure
        Log.w(TAG, "Could not observe playtime history; reporting empty history", failure)
        emit(PlaytimeHistory())
    }

    suspend fun refresh(context: Context) {
        try {
            if (!AppProcess.isMain(context)) return
            withContext(Dispatchers.IO) { refreshMutex.withLock { archiveCheckpoints(context) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Playtime is auxiliary: retain journal checkpoints and never fail app startup/foregrounding.
            Log.w(TAG, "Could not refresh playtime checkpoints", failure)
        }
    }

    /** 把日志检查点归档入库；失败时抛出。调用方持有 [refreshMutex]。 */
    private suspend fun archiveCheckpoints(context: Context) {
        val store = PlaytimeCheckpointStore(context.applicationContext.noBackupFilesDir)
        val checkpoints = PlaytimeRecordLogic.merge(store.readAll())
        if (checkpoints.isEmpty()) return
        val database = GamePlaytimeDatabase.get(context)
        database.withTransaction {
            checkpoints.forEach { snapshot ->
                database.records().merge(snapshot.toRecordEntity())
                for (day in snapshot.days) {
                    database.days().merge(snapshot.toDayEntity(day))
                }
            }
        }
        checkpoints.filter(PlaytimeRecordSnapshot::closed)
            .forEach { store.deleteClosed(it.recordId) }
    }

    /** 每个游戏键的累计时长；键不一定还在游戏库里。 */
    internal suspend fun totals(context: Context): Map<String, Long> = withContext(Dispatchers.IO) {
        GamePlaytimeDatabase.get(context).records().totals().associate { it.gameUri to it.totalMillis }
    }

    /** 某个键下的全部记录（含按天明细），供档案详情与导出使用。 */
    internal suspend fun snapshots(context: Context, key: String): List<PlaytimeRecordSnapshot> =
        withContext(Dispatchers.IO) {
            val database = GamePlaytimeDatabase.get(context)
            database.withTransaction {
                val days = database.days().readGame(key).groupBy(PlaytimeDayEntity::recordId)
                database.records().readGame(key).map { record ->
                    record.toSnapshot().copy(
                        days = days[record.recordId].orEmpty().map { PlaytimeDay(it.epochDay, it.durationMillis) },
                    )
                }
            }
        }

    /**
     * 关联档案时把 [from] 的记录并入 [to]，两者都是档案自己的键，不会涉及其他游戏。
     * 记录 id 是合并依据：同一段游玩已经在 [to] 里时取较大值，不会重复累计。
     * 先归档日志检查点，归档失败就不搬，留待重试；之后仍写着旧键的检查点会按记录 id 续到新位置。
     */
    internal suspend fun transfer(context: Context, from: String, to: String, packageName: String) {
        if (from == to) return
        withContext(Dispatchers.IO) {
            refreshMutex.withLock {
                archiveCheckpoints(context)
                GamePlaytimeDatabase.get(context).transferGame(from, to, packageName)
            }
        }
    }

    /** 永久删除 [key] 的时长。异常退出留下的检查点一并清除，否则下次归档会把它们重新写回来。 */
    internal suspend fun delete(context: Context, key: String) = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            archiveCheckpoints(context)
            val database = GamePlaytimeDatabase.get(context)
            val recordIds = database.withTransaction {
                val ids = database.records().readGame(key).map { it.recordId }
                database.days().deleteGame(key)
                database.records().deleteGame(key)
                ids
            }
            val store = PlaytimeCheckpointStore(context.applicationContext.noBackupFilesDir)
            recordIds.forEach(store::delete)
        }
    }

    /** [isCurrentBinding] must be an in-memory check. Document reads happen before this call. */
    internal suspend fun importRuntimeModule(
        context: Context,
        gameUri: String,
        packageName: String,
        records: List<RuntimeModulePlaytimeRecord>,
        isCurrentBinding: () -> Boolean,
    ): Boolean {
        if (!AppProcess.isMain(context) || gameUri.isBlank() || packageName.isBlank()) return false
        return try {
            withContext(Dispatchers.IO) {
                if (records.isEmpty()) return@withContext isCurrentBinding()
                val key = GameDataKeys.of(context, gameUri).playtime
                val snapshots = runtimeModulePlaytimeSnapshots(key, packageName, records)
                // 读取期间换了档案的话，这批记录不属于新的键。
                GamePlaytimeDatabase.get(context).importRuntimeModuleSnapshots(key, snapshots) {
                    isCurrentBinding() && GameDataKeys.of(context, gameUri).playtime == key
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Could not import runtime module playtime", failure)
            false
        }
    }
}
