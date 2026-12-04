package com.monthbird.app.hub.db

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema migrations for the hub database.
 *
 * Kept in `commonMain` so both hosts run the same statements: a headless hub and
 * an Android wall sharing a file format is only true if they also share how that
 * format changed.
 *
 * The rule these follow: a migration must preserve what the user can see. The
 * wall holds calendars, local events and — from v2 — tables. Anything that drops
 * a column has to have had its data moved somewhere first, and every migration
 * gets a test that opens a v(N-1) file and reads it back.
 */
object HubMigrations {

    /**
     * v1 → v2: tables.
     *
     * Purely additive: two new tables, nothing existing touched. That is the
     * easy kind, and it is worth stating why it was chosen — a table could have
     * been modelled as a new `LocalEventKind` with a JSON payload, which would
     * have avoided a migration entirely and made every table query a blob parse.
     * The write pattern decided it: a cell edit is one row here, and a whole-file
     * rewrite there.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `tables` (
                    `id` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `row_axis` TEXT NOT NULL,
                    `col_axis` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `row_count` INTEGER NOT NULL DEFAULT 0,
                    `col_count` INTEGER NOT NULL DEFAULT 0,
                    `ord` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `table_cells` (
                    `table_id` TEXT NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `col_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `color_index` INTEGER NOT NULL,
                    PRIMARY KEY(`table_id`, `row_index`, `col_index`)
                )
                """.trimIndent()
            )
            // Declared as an index in the entity, so the schema has to carry it
            // or Room refuses to open the file.
            connection.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_table_cells_table_id` " +
                    "ON `table_cells` (`table_id`)"
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
