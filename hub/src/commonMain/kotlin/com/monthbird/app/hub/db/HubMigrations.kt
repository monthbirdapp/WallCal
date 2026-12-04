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

    /**
     * v2 → v3: checklists.
     *
     * Additive again, and deliberately so. A checklist item could have been a
     * `table_cells` row in a one-column table, and that would have needed no
     * migration at all. It is its own table because the two disagree on the one
     * thing that matters for editing: a cell is addressed by position, an item
     * by a stable id, and a list that renumbers itself when a row is deleted
     * would make a paired phone's tick land on the wrong entry.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `checklists` (
                    `id` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `due` TEXT NOT NULL DEFAULT '',
                    `done` INTEGER NOT NULL DEFAULT 0,
                    `ord` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `checklist_items` (
                    `list_id` TEXT NOT NULL,
                    `item_id` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `done` INTEGER NOT NULL DEFAULT 0,
                    `color_index` INTEGER NOT NULL DEFAULT -1,
                    `due` TEXT NOT NULL DEFAULT '',
                    `ord` INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(`list_id`, `item_id`)
                )
                """.trimIndent()
            )
            connection.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_checklist_items_list_id` " +
                    "ON `checklist_items` (`list_id`)"
            )
        }
    }

    /**
     * v3 → v4: the time a task was given.
     *
     * A checklist only had a day; "Saturday 09:00–10:00" could not be expressed
     * and "remind me at 09:00" had nowhere to live. All four columns are
     * additive and nullable-or-defaulted, so an existing list keeps meaning
     * exactly what it did: a day with no slot, no reminder, nobody assigned.
     *
     * This is also the change that stops tasks needing their own table. A task
     * is a checklist whose `due` is set; giving it a slot only fills in more of
     * the same row, so there is still one record and still one revision.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "ALTER TABLE `checklists` ADD COLUMN `start_minute` INTEGER"
            )
            connection.execSQL(
                "ALTER TABLE `checklists` ADD COLUMN `duration_minutes` " +
                    "INTEGER NOT NULL DEFAULT 60"
            )
            connection.execSQL(
                "ALTER TABLE `checklists` ADD COLUMN `remind_minute` INTEGER"
            )
            connection.execSQL(
                "ALTER TABLE `checklists` ADD COLUMN `assignee` TEXT NOT NULL DEFAULT ''"
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}
