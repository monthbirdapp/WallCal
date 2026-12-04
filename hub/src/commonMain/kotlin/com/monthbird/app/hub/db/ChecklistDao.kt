package com.monthbird.app.hub.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface ChecklistDao {

    // ---- metadata -----------------------------------------------------------

    @Query("SELECT * FROM checklists ORDER BY ord, created_at")
    suspend fun metas(): List<ChecklistMetaEntity>

    @Query("SELECT * FROM checklists WHERE id = :id")
    suspend fun meta(id: String): ChecklistMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: ChecklistMetaEntity)

    @Query("DELETE FROM checklists WHERE id = :id")
    suspend fun deleteMeta(id: String)

    @Query("DELETE FROM checklist_items WHERE list_id = :id")
    suspend fun deleteItems(id: String)

    /** Deleting a list must not leave orphan items behind. */
    @Transaction
    suspend fun delete(id: String) {
        deleteItems(id)
        deleteMeta(id)
    }

    // ---- items --------------------------------------------------------------

    @Query("SELECT * FROM checklist_items WHERE list_id = :id ORDER BY ord, item_id")
    suspend fun items(id: String): List<ChecklistItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItem(item: ChecklistItemEntity)

    @Query("DELETE FROM checklist_items WHERE list_id = :id AND item_id = :itemId")
    suspend fun deleteItem(id: String, itemId: String)

    /**
     * Ticks one item without rewriting the list.
     *
     * A tick is the most frequent write a chore chart sees — several times a day
     * — so it must be one row update, not a delete-and-reinsert of the list that
     * would also churn [ord] and the revision.
     */
    @Query(
        "UPDATE checklist_items SET done = :done " +
            "WHERE list_id = :id AND item_id = :itemId"
    )
    suspend fun setDone(id: String, itemId: String, done: Boolean)

    @Query(
        "UPDATE checklist_items SET text = :text " +
            "WHERE list_id = :id AND item_id = :itemId"
    )
    suspend fun setText(id: String, itemId: String, text: String)

    @Query("UPDATE checklist_items SET ord = :ord WHERE list_id = :id AND item_id = :itemId")
    suspend fun setOrd(id: String, itemId: String, ord: Int)

    /** Sets or clears the due day ("" clears it, turning a task back into a line). */
    @Query("UPDATE checklist_items SET due = :due WHERE list_id = :id AND item_id = :itemId")
    suspend fun setDue(id: String, itemId: String, due: String)

    /**
     * Sets or clears the whole list's day, slot and reminder in one statement.
     *
     * One statement on purpose: a list moving from "Saturday 09:00–10:00" to
     * "no date" must not exist for a revision as "Saturday, no slot, reminder at
     * 09:00". Null for [startMinute] and [remindMinute] clears them; null for
     * [due] clears the day and both times together, which is the same rule
     * `Checklist.scheduledFor` applies in memory.
     */
    @Query(
        "UPDATE checklists SET due = :due, start_minute = :startMinute, " +
            "duration_minutes = :durationMinutes, remind_minute = :remindMinute, " +
            "updated_at = :now WHERE id = :id"
    )
    suspend fun setSchedule(
        id: String,
        due: String,
        startMinute: Int?,
        durationMinutes: Int,
        remindMinute: Int?,
        now: Long,
    )

    /** Who does it: a member fingerprint, or "" to unassign. */
    @Query("UPDATE checklists SET assignee = :assignee WHERE id = :id")
    suspend fun setAssignee(id: String, assignee: String)

    /** Highest ord in a list, or -1 when it is empty; the next item goes after it. */
    @Query("SELECT MAX(ord) FROM checklist_items WHERE list_id = :id")
    suspend fun maxOrd(id: String): Int?

    /**
     * Rewrites the whole order as one transaction.
     *
     * Reordering a list is inherently a multi-row change, and doing it as N
     * separate updates let an observer see a half-reordered list (two items in
     * the same slot) on the revision signal. One transaction means one
     * revision, one consistent state.
     */
    @Transaction
    suspend fun reorder(id: String, orderedItemIds: List<String>) {
        orderedItemIds.forEachIndexed { index, itemId -> setOrd(id, itemId, index) }
    }

    /** Removes every ticked item in one statement. */
    @Query("DELETE FROM checklist_items WHERE list_id = :id AND done = 1")
    suspend fun clearDone(id: String)

    /** Item count and done count per list, for a menu that shows progress. */
    @Query(
        "SELECT list_id AS id, COUNT(*) AS total, SUM(CASE WHEN done = 1 THEN 1 ELSE 0 END) " +
            "AS done FROM checklist_items GROUP BY list_id"
    )
    suspend fun counts(): List<ChecklistCount>
}

/** Projection for [ChecklistDao.counts]. */
data class ChecklistCount(
    val id: String,
    val total: Int,
    val done: Int,
)
