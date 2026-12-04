package com.monthbird.app.hub.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface TableDao {

    // ---- metadata -----------------------------------------------------------

    @Query("SELECT * FROM tables ORDER BY ord, created_at")
    suspend fun metas(): List<TableMetaEntity>

    @Query("SELECT * FROM tables WHERE id = :id")
    suspend fun meta(id: String): TableMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: TableMetaEntity)

    @Query("DELETE FROM tables WHERE id = :id")
    suspend fun deleteMeta(id: String)

    @Query("DELETE FROM table_cells WHERE table_id = :id")
    suspend fun deleteCells(id: String)

    /** Deleting the shape must not leave orphan cells behind. */
    @Transaction
    suspend fun delete(id: String) {
        deleteCells(id)
        deleteMeta(id)
    }

    // ---- cells --------------------------------------------------------------

    @Query("SELECT * FROM table_cells WHERE table_id = :id ORDER BY row_index, col_index")
    suspend fun cells(id: String): List<TableCellEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCell(cell: TableCellEntity)

    @Query(
        "DELETE FROM table_cells WHERE table_id = :id " +
            "AND row_index = :row AND col_index = :col"
    )
    suspend fun deleteCell(id: String, row: Int, col: Int)

    /** An empty cell and a missing row are the same thing; the caller picks one. */
    @Transaction
    suspend fun writeCell(id: String, row: Int, col: Int, text: String, colorIndex: Int) {
        if (text.isEmpty() && colorIndex < 0) {
            // Clearing a cell is a delete, not an empty row: otherwise a table
            // that was typed into and then erased keeps growing, and its
            // rowCount would stay extended forever.
            deleteCell(id, row, col)
        } else {
            upsertCell(TableCellEntity(id, row, col, text, colorIndex))
        }
    }

    /** Cell count per table, for a menu that shows "empty" without loading cells. */
    @Query("SELECT table_id AS id, COUNT(*) AS n FROM table_cells GROUP BY table_id")
    suspend fun cellCounts(): List<TableCellCount>
}

/** Projection for [TableDao.cellCounts]. */
data class TableCellCount(
    val id: String,
    val n: Int,
)
