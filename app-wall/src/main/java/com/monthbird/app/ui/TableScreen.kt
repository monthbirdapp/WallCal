package com.monthbird.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.table.Cell
import com.monthbird.app.table.CellKey
import com.monthbird.app.table.Kind
import com.monthbird.app.table.Table
import com.monthbird.app.table.TableClock
import com.monthbird.app.ui.theme.LocalAppPalette
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import com.monthbird.app.ui.theme.gridPaletteOf
import java.time.LocalDate
import java.time.LocalTime

/**
 * A table on the wall, with its editor.
 *
 * The screen is deliberately thin: the grid is [TableGridView] (a classic View,
 * the same reason the month grid is one) and everything here is chrome — which
 * table is shown, and the dialog that edits one cell.
 *
 * Tapping a cell opens the editor rather than opening "something the cell
 * refers to". That is the calendar/table distinction in one interaction: on the
 * month grid a tap asks a question, here a tap edits the answer.
 */
@Composable
fun TableScreen(
    vm: MonthbirdViewModel,
    modifier: Modifier = Modifier.fillMaxSize(),
    /** Reports the table on screen so the host can publish one snapshot. */
    onPublish: (Table) -> Unit = {},
) {
    val tables by vm.tables.collectAsState()
    val current by vm.currentTable.collectAsState()
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    val emptyText = stringResource(R.string.table_empty)

    // The cell being edited, as (row, col). Null closes the dialog.
    var editing by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var showNew by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf<Table?>(null) }
    var renaming by remember { mutableStateOf<Table?>(null) }

    // "Now" is resolved here rather than inside the View, for the reason
    // TableClock documents: a render must be a pure function of its input.
    val today = remember { LocalDate.now() }
    val nowHour = remember { LocalTime.now().hour }

    Column(modifier.padding(Spacing.s)) {
        TableToolbar(
            tables = tables,
            current = current,
            onPick = { vm.selectTable(it) },
            onNew = { showNew = true },
            onRename = { renaming = current },
            onDelete = { confirmingDelete = current },
        )
        Spacer(Modifier.height(Spacing.s))

        if (current == null) {
            EmptyTables(onNew = { showNew = true }, modifier = Modifier.weight(1f))
            return@Column
        }

        val t = current!!
        // The "now" marks depend on the axes: a timetable's is a weekday column
        // and a meal plan's is a meal row. Derived here so the View stays a
        // pure painter.
        val nowCol = TableClock.columnFor(t.colAxis, today)
            .takeIf { it in 0 until t.colCount() } ?: -1
        val nowRow = TableClock.rowFor(t.rowAxis, nowHour)
            .takeIf { it in 0 until t.rowCount() } ?: -1

        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context -> TableGridView(context) },
            update = { view ->
                view.setPalette(palette)
                view.listener = object : TableGridView.Listener {
                    override fun onCellTap(row: Int, col: Int) { editing = row to col }
                }
                val model = TableGridView.Model(
                    table = t,
                    todayCol = nowCol,
                    todayRow = nowRow,
                    fontScale = fontScale,
                    uiScale = uiScale,
                    emptyText = emptyText,
                )
                view.setModel(model)
                // The published snapshot is owned by CalendarScreen, which
                // knows which mode is on screen. Publishing from here left a
                // table snapshot behind after a switch back to the month: this
                // screen is gone but WallSnapshot still described it, so every
                // remote frame showed a timetable while the wall showed the
                // month (or the setup card).
                onPublish(t)
            },
        )

        Spacer(Modifier.height(Spacing.s))
        TableSizeControls(
            rows = t.rowCount(),
            cols = t.colCount(),
            onResize = { r, c -> vm.resizeTable(t.id, r, c) },
        )
        Text(
            stringResource(R.string.table_shared_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }

    editing?.let { (row, col) ->
        CellEditor(
            table = current!!,
            row = row,
            col = col,
            onDismiss = { editing = null },
            onSave = { text, color ->
                vm.writeCell(current!!.id, row, col, text, color)
                editing = null
            },
        )
    }

    if (showNew) {
        NewTableDialog(
            onDismiss = { showNew = false },
            onCreate = { kind ->
                vm.createTable(kind)
                // Table mode is the reason someone opens this dialog; switching
                // to it is the only useful outcome of pressing "new".
                vm.setViewMode(com.monthbird.app.hub.lan.ViewMode.TABLE)
                showNew = false
            },
        )
    }

    renaming?.let { table ->
        RenameDialog(
            initial = table.title,
            onDismiss = { renaming = null },
            onSave = { vm.renameTable(table.id, it); renaming = null },
        )
    }

    confirmingDelete?.let { table ->
        AlertDialog(
            onDismissRequest = { confirmingDelete = null },
            title = { Text(stringResource(R.string.table_delete)) },
            text = {
                Column {
                    Text((stringResource(R.string.table_delete_body)))
                    Spacer(Modifier.height(Spacing.s))
                    Text(table.title, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteTable(table.id)
                    confirmingDelete = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * The "now" marks for a table, from its own axes.
 *
 * Kept next to the screen because both the wall and the remote renderer ask for
 * them; the rules live in [TableClock] so the two answers cannot diverge.
 */
internal fun tableNowCol(t: Table): Int =
    TableClock.columnFor(t.colAxis, LocalDate.now())
        .takeIf { it in 0 until t.colCount() } ?: -1

internal fun tableNowRow(t: Table): Int =
    TableClock.rowFor(t.rowAxis, LocalTime.now().hour)
        .takeIf { it in 0 until t.rowCount() } ?: -1

@Composable
private fun TableToolbar(
    tables: List<Table>,
    current: Table?,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tables.forEach { t ->
            val active = t.id == current?.id
            Box(
                Modifier
                    .heightIn(min = Touch.minTarget)
                    .clip(RoundedCornerShape(Spacing.s))
                    .background(
                        if (active) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface
                    )
                    .clickable { onPick(t.id) }
                    .padding(horizontal = Spacing.m),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(Spacing.xs))
        }
        TextButton(onClick = onNew) { Text(stringResource(R.string.table_new)) }
        if (current != null) {
            TextButton(onClick = onRename) { Text(stringResource(R.string.rename_wall)) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.remove)) }
        }
    }
}

@Composable
private fun EmptyTables(onNew: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Text(stringResource(R.string.table_none), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.table_none_body),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onNew) { Text(stringResource(R.string.table_new)) }
        }
    }
}

/**
 * Row and column steppers.
 *
 * Steppers rather than a drag handle because a wall is touched with a finger at
 * arm's length: a one-dp drag would be unusable, and the shape of a table is a
 * discrete thing (you do not have 7.4 columns).
 */
@Composable
private fun TableSizeControls(rows: Int, cols: Int, onResize: (Int, Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton(
            label = stringResource(R.string.table_add_row),
            enabled = rows < Table.MAX_DIMENSION,
            onClick = { onResize(rows + 1, cols) },
        )
        StepButton(
            label = stringResource(R.string.table_remove_row),
            enabled = rows > 1,
            onClick = { onResize(rows - 1, cols) },
        )
        Text("$rows x $cols", style = MaterialTheme.typography.labelLarge)
        StepButton(
            label = stringResource(R.string.table_add_col),
            enabled = cols < Table.MAX_DIMENSION,
            onClick = { onResize(rows, cols + 1) },
        )
        StepButton(
            label = stringResource(R.string.table_remove_col),
            enabled = cols > 1,
            onClick = { onResize(rows, cols - 1) },
        )
    }
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/** Text + colour for one cell. The whole editor for a table. */
@Composable
private fun CellEditor(
    table: Table,
    row: Int,
    col: Int,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
) {
    val existing = table.cells[CellKey(row, col)]
    var text by remember(row, col) { mutableStateOf(existing?.text.orEmpty()) }
    var color by remember(row, col) { mutableStateOf(existing?.colorIndex ?: -1) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            // The address, not "Cell": "周二 · 第2节" tells the user which cell
            // the dialog is about, which a generic title does not.
            Text("${table.colLabel(col)} · ${table.rowLabel(row)}")
        },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(200) },
                    label = { Text(stringResource(R.string.table_edit_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(Spacing.m))
                Text(stringResource(R.string.table_color), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(Spacing.xs))
                ColorRow(selected = color, onSelect = { color = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text, color) }) {
                Text(stringResource(R.string.table_save))
            }
        },
        dismissButton = {
            Row {
                if (existing != null) {
                    TextButton(onClick = { onSave("", -1) }) {
                        Text(stringResource(R.string.table_clear_cell))
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun ColorRow(selected: Int, onSelect: (Int) -> Unit) {
    val dots = LocalAppPalette.current.let {
        com.monthbird.app.ui.theme.gridPaletteOf(it).dots
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(Touch.minTarget)
                .clickable { onSelect(-1) },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected == -1) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
            )
        }
        dots.forEachIndexed { index, argb ->
            Box(
                Modifier
                    .size(Touch.minTarget)
                    .clickable { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(if (selected == index) 28.dp else 24.dp)
                        .clip(CircleShape)
                        .background(androidx.compose.ui.graphics.Color(argb))
                )
            }
        }
    }
}

@Composable
private fun NewTableDialog(onDismiss: () -> Unit, onCreate: (Kind) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.table_new)) },
        text = {
            Column {
                Kind.entries.forEach { kind ->
                    val label = when (kind) {
                        Kind.TIMETABLE -> R.string.table_kind_timetable
                        Kind.MEAL -> R.string.table_kind_meal
                        Kind.CHORE -> R.string.table_kind_chore
                        Kind.CUSTOM -> R.string.table_kind_custom
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Touch.minTarget)
                            .clickable { onCreate(kind) }
                            .padding(vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.table_rename)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.take(40) },
                label = { Text(stringResource(R.string.table_title_hint)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.trim().ifEmpty { initial }) }) {
                Text(stringResource(R.string.table_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
