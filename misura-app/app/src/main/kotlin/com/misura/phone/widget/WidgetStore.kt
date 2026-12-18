package com.misura.phone.widget

import com.misura.core.widget.HabitRecord
import com.misura.core.widget.migrated
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.StorageUnavailableException
import com.misura.phone.store.WidgetRow
import com.misura.phone.store.codec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The kept habit widgets, one encrypted row each (strict, as trip facts: never written in plain text when the key is unavailable).
 * A row that can't be read is left alone and not listed. Changes run one at a time; [changes] ticks after each.
 */
class RoomWidgetStore(db: MisuraDb, private val cipher: StorageCipher = StorageCipher.shared) {
    private val dao = db.dao()
    private val lock = Mutex()
    private val tick = MutableStateFlow(0)
    val changes: StateFlow<Int> = tick
    /** Runs after every committed change, on the writer's IO context (one owner: [Widgets], to keep the watched apps in step). */
    @Volatile var committed: (suspend () -> Unit)? = null

    suspend fun all(): List<HabitRecord> = withContext(Dispatchers.IO) {
        // A description from before the finish rule reads as today's (migrated: minutes → finish); it is written so on its next change.
        dao.widgets().mapNotNull { r -> cipher.decrypt(r.json)?.let { runCatching { codec.decodeFromString(HabitRecord.serializer(), it) }.getOrNull() } }
            .map { it.copy(spec = it.spec.migrated()) }
            .sortedBy { it.createdAt }
    }

    /** Adds or replaces [r] by its id. */
    suspend fun put(r: HabitRecord) = write { dao.upsertWidget(WidgetRow(r.id, seal(r))); true }

    /** Changes the row [id] with [f]; a missing row is left alone, an unreadable one stops the write. Ticks only on a real change. */
    suspend fun update(id: String, f: (HabitRecord) -> HabitRecord) = write {
        val old = dao.widget(id)?.json ?: return@write false
        val plain = cipher.decrypt(old) ?: throw StorageUnavailableException()
        val r = codec.decodeFromString(HabitRecord.serializer(), plain).let { it.copy(spec = it.spec.migrated()) }
        val next = f(r)
        if (next != r) dao.upsertWidget(WidgetRow(id, seal(next)))
        next != r
    }

    suspend fun remove(id: String) = write { dao.deleteWidget(id); true }

    private fun seal(r: HabitRecord) = cipher.encryptStrict(codec.encodeToString(HabitRecord.serializer(), r)) ?: throw StorageUnavailableException()

    private suspend fun write(block: suspend () -> Boolean) {
        if (withContext(Dispatchers.IO) { lock.withLock { block() } }) { tick.value++; withContext(Dispatchers.IO) { committed?.invoke() } }
    }
}
