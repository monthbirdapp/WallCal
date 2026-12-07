package com.monthbird.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Kind
import com.monthbird.app.checklist.Leftover
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import com.monthbird.app.ui.theme.gridPaletteOf
import com.monthbird.app.ui.theme.LocalAppPalette
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Defaults when a time control is opened on a task that has none yet. */
private const val DEFAULT_SLOT_MINUTE = 9 * 60
private const val DEFAULT_REMIND_MINUTE = 9 * 60

/**
 * A checklist on the wall, and the task it becomes with a date.
 *
 * The list itself is [ChecklistView] — a classic View, for the reason that class
 * documents: every tick repaints the list, and Compose text on this panel is the
 * one cost that would make a shopping list feel broken.
 *
 * The screen is chrome: which list is shown, the add field, and the three dialogs
 * that need a decision (new list, rename, and — the important one — what happens
 * to the lines nobody ticked when the task is closed).
 */
@Composable
fun ChecklistScreen(
    vm: MonthbirdViewModel,
    modifier: Modifier = Modifier.fillMaxSize(),
    /** Reports the list on screen so the host can publish one snapshot. */
    onPublish: (Checklist) -> Unit = {},
) {
    val lists by vm.checklists.collectAsState()
    val current by vm.currentChecklist.collectAsState()
    // Who a task can be given to. The wall already knows its paired members —
    // the same list the timeline colours by — so assignment needs no new
    // source, only a picker over what is already here.
    val members by vm.memberProfiles.collectAsState()
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    val emptyText = stringResource(R.string.checklist_empty)

    var showNew by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Checklist?>(null) }
    var closing by remember { mutableStateOf<Checklist?>(null) }
    var adding by remember { mutableStateOf("") }
    var editingItem by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingSlot by remember { mutableStateOf<Int?>(null) }
    var editingReminder by remember { mutableStateOf<Int?>(null) }
    var editingAssignee by remember { mutableStateOf(false) }

    val today = remember { LocalDate.now() }
    // The same breakpoint the rest of the wall uses for "this panel is short".
    // On 320 dp every fixed row is taken from the list itself, which is the only
    // thing on this screen anyone actually reads.
    val short = com.monthbird.app.ui.theme.uiScreenHeightDp() < 420

    Column(modifier.padding(Spacing.s)) {
        ChecklistToolbar(
            lists = lists,
            current = current,
            short = short,
            onPick = { vm.selectChecklist(it) },
            onNew = { showNew = true },
            onRename = { renaming = current },
            onDelete = { current?.let { vm.deleteChecklist(it.id) } },
        )
        Spacer(Modifier.height(Spacing.s))

        val list = current
        if (list == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.checklist_none),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.checklist_none_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = Spacing.xs, start = Spacing.l, end = Spacing.l),
                    )
                    TextButton(onClick = { showNew = true }) {
                        Text(stringResource(R.string.checklist_new))
                    }
                }
            }
            return@Column
        }

        // The rows, flattened here so the View does no model work per frame.
        val rows = remember(list, fontScale) {
            list.items.map { item ->
                ChecklistView.Row(
                    id = item.id,
                    text = item.text,
                    done = item.done,
                    // A per-item day only appears when it differs from the list's
                    // own day — otherwise every row of a Saturday task would
                    // repeat "周六" and say nothing.
                    hint = item.due
                        ?.takeIf { it != list.due }
                        ?.let { dueShort(it, today) }
                        .orEmpty(),
                    colorIndex = item.colorIndex,
                )
            }
        }
        val model = ChecklistView.Model(
            title = list.title,
            rows = rows,
            progress = list.progress,
            // The header line is the one place a task's when is spelled out in
            // full: "12月6日 09:00–10:30" for a slot, "12月6日 09:00 提醒" for a
            // reminder, "12月6日" for a whole-day task. Built here, not in the
            // View, because it needs strings and the View must not.
            dueLabel = list.due?.let { day ->
                buildString {
                    append(dueShort(day, today))
                    val start = list.startMinute
                    val remind = list.remindMinute
                    when {
                        start != null -> {
                            append(' ').append(OccurrenceText.clock(start))
                            list.endMinute?.let { append('–').append(OccurrenceText.clock(it)) }
                        }
                        remind != null ->
                            append(' ').append(stringResource(R.string.checklist_remind_at, OccurrenceText.clock(remind)))
                    }
                }
            }.orEmpty(),
            closed = list.done,
            emptyText = emptyText,
            fontScale = fontScale,
            uiScale = uiScale,
            // The chip above says "买菜 0/2" and the time row says when; the
            // band would repeat both and cost two rows on a short panel.
            showHeader = !short,
        )

        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context -> ChecklistView(context) },
            update = { view ->
                view.setPalette(palette)
                view.listener = object : ChecklistView.Listener {
                    override fun onToggle(itemId: String) {
                        val item = list.item(itemId) ?: return
                        vm.toggleChecklistItem(list.id, itemId, !item.done)
                    }

                    override fun onRowClick(itemId: String) {
                        val item = list.item(itemId) ?: return
                        editingItem = itemId to item.text
                    }
                }
                view.setModel(model)
                onPublish(list)
            },
        )

        Spacer(Modifier.height(Spacing.s))
        ChecklistActions(
            list = list,
            adding = adding,
            onAddingChange = { adding = it },
            onAdd = {
                vm.addChecklistItem(list.id, adding)
                adding = ""
            },
            onSchedule = { vm.scheduleChecklist(list.id, it) },
            onClose = { closing = list },
            onReopen = { vm.scheduleChecklist(list.id, list.due) },
            onEditSlot = { current -> editingSlot = current ?: DEFAULT_SLOT_MINUTE },
            onEditReminder = { current -> editingReminder = current ?: DEFAULT_REMIND_MINUTE },
            onClearTimes = {
                vm.slotChecklist(list.id, null)
                vm.remindChecklist(list.id, null)
            },
            members = members,
            // A button only when there is somebody to pick. With no paired
            // members the control would open an empty sheet, and a wall that
            // offers a dead control reads as broken rather than as unconfigured.
            onAssign = if (members.isEmpty()) null else ({ editingAssignee = true }),
            short = short,
            today = today,
        )
    }

    if (editingAssignee) {
        AssigneeDialog(
            members = members,
            current = current?.assignee.orEmpty(),
            onDismiss = { editingAssignee = false },
            onPick = { fingerprint ->
                editingAssignee = false
                current?.let { vm.assignChecklist(it.id, fingerprint) }
            },
        )
    }

    // The two pickers are the same widget with a different range and a
    // different meaning; keeping them as one composable is what stops the slot
    // control from quietly acquiring reminder semantics (or the reverse).
    editingSlot?.let { minute ->
        TimePickerDialog(
            title = stringResource(R.string.checklist_slot_pick),
            initial = minute,
            onDismiss = { editingSlot = null },
            onPick = { picked ->
                editingSlot = null
                current?.let { vm.slotChecklist(it.id, picked) }
            },
        )
    }

    editingReminder?.let { minute ->
        TimePickerDialog(
            title = stringResource(R.string.checklist_remind_pick),
            initial = minute,
            onDismiss = { editingReminder = null },
            onPick = { picked ->
                editingReminder = null
                current?.let { vm.remindChecklist(it.id, picked) }
            },
        )
    }

    if (showNew) {
        NewChecklistDialog(
            onDismiss = { showNew = false },
            onPick = { kind ->
                showNew = false
                vm.createChecklist(kind)
            },
        )
    }

    renaming?.let { target ->
        RenameChecklistDialog(
            initial = target.title,
            onDismiss = { renaming = null },
            onConfirm = { title ->
                renaming = null
                vm.renameChecklist(target.id, title)
            },
        )
    }

    closing?.let { target ->
        CloseChecklistDialog(
            list = target,
            onDismiss = { closing = null },
            onConfirm = { leftover ->
                closing = null
                vm.closeChecklist(target.id, leftover)
            },
        )
    }

    // The dialog outlives the `list` local, which is scoped to the Column above,
    // so it captures an id rather than the object.
    editingItem?.let { (itemId, text) ->
        val listId = current?.id
        EditItemDialog(
            initial = text,
            onDismiss = { editingItem = null },
            onConfirm = { next ->
                editingItem = null
                if (listId != null) vm.renameChecklistItem(listId, itemId, next)
            },
        )
    }
}

/** The list chips, and the three whole-list actions. */
@Composable
private fun ChecklistToolbar(
    lists: List<Checklist>,
    current: Checklist?,
    short: Boolean = false,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    // Chips and the whole-list actions share one scrolling row. Two rows cost
    // 72 px of a 480 px panel — most of a list row — and "rename"/"delete" are
    // used far less often than the list itself, so on a short panel they sit
    // past the visible chips rather than above them.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        lists.forEach { list ->
            val active = list.id == current?.id
            Surface(
                shape = RoundedCornerShape(50),
                color = if (active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .heightIn(min = if (short) 34.dp else Touch.minTarget)
                    .clickable { onPick(list.id) },
            ) {
                // Title plus progress: "买菜 2/5" answers "is it done?" from
                // the chip, without opening the list.
                Text(
                    if (list.items.isEmpty()) list.title
                    else "${list.title}  ${list.progress}",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.xs),
                )
            }
            Spacer(Modifier.width(Spacing.xs))
        }
        TextButton(onClick = onNew) { Text(stringResource(R.string.checklist_new)) }
        if (current != null) {
            TextButton(onClick = onRename) {
                Text(stringResource(R.string.rename_wall))
            }
            TextButton(onClick = onDelete) {
                Text(stringResource(R.string.remove))
            }
        }
    }
}

/**
 * Add field, schedule, and close.
 *
 * Kept as flat rows rather than a bottom bar so it degrades on a 320 dp panel:
 * the add field shrinks, and the day chips scroll.
 */
@Composable
private fun ChecklistActions(
    list: Checklist,
    adding: String,
    onAddingChange: (String) -> Unit,
    onAdd: () -> Unit,
    onSchedule: (LocalDate?) -> Unit,
    onClose: () -> Unit,
    onReopen: () -> Unit,
    /** Opens the slot picker; the argument is the current start, or null. */
    onEditSlot: (Int?) -> Unit = {},
    /** Opens the reminder picker; the argument is the current minute, or null. */
    onEditReminder: (Int?) -> Unit = {},
    /** Clears both the slot and the reminder. */
    onClearTimes: () -> Unit = {},
    /** The members a task can be given to; empty hides the control. */
    members: List<com.monthbird.app.hub.model.MemberProfile> = emptyList(),
    /** Opens the assignee picker, or null when there is nobody to pick. */
    onAssign: (() -> Unit)? = null,
    short: Boolean = false,
    today: LocalDate,
) {
    Column {
        // Scheduling is the one control that turns a list into a task, so it sits
        // on its own row with the day it will land on spelled out. The row
        // scrolls horizontally rather than wrapping: on 320 dp the four controls
        // together are wider than the panel, and a wrapped row would grow taller
        // than the list it is competing with.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(
                rememberScrollState()
            ),
        ) {
            Text(
                stringResource(R.string.checklist_when),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(Spacing.xs))
            DayChip(stringResource(R.string.checklist_today), list.due == today) {
                onSchedule(if (list.due == today) null else today)
            }
            Spacer(Modifier.width(Spacing.xs))
            DayChip(stringResource(R.string.checklist_tomorrow), list.due == today.plusDays(1)) {
                onSchedule(if (list.due == today.plusDays(1)) null else today.plusDays(1))
            }
            if (list.due != null) {
                Spacer(Modifier.width(Spacing.xs))
                TextButton(onClick = { onSchedule(null) }) {
                    Text(stringResource(R.string.checklist_unschedule))
                }
                Spacer(Modifier.width(Spacing.xs))
                // Two different meanings, two controls: a slot holds an hour on
                // the calendar, a reminder just pings. A single "time" field
                // would force every reminder to also occupy the hour.
                DayChip(
                    label = list.startMinute?.let { OccurrenceText.clock(it) }
                        ?: stringResource(R.string.checklist_slot_add),
                    selected = list.startMinute != null,
                    onClick = { onEditSlot(list.startMinute) },
                )
                Spacer(Modifier.width(Spacing.xs))
                DayChip(
                    label = list.remindMinute
                        ?.let { stringResource(R.string.checklist_remind_at, OccurrenceText.clock(it)) }
                        ?: stringResource(R.string.checklist_remind_add),
                    selected = list.remindMinute != null,
                    onClick = { onEditReminder(list.remindMinute) },
                )
                if (list.startMinute != null || list.remindMinute != null) {
                    TextButton(onClick = { onClearTimes() }) {
                        Text(stringResource(R.string.remove))
                    }
                }
            }
            // Assignment lives on the same row as the time: both are "what kind
            // of task is this" facts, and a separate row for a chip that is
            // usually empty would cost a whole list line on a short panel.
            // Not gated on `due`: giving an undated list an owner is a normal
            // thing to do ("Dad's shopping list"), and the model allows it.
            if (onAssign != null) {
                Spacer(Modifier.width(Spacing.xs))
                val assigned = members.firstOrNull { it.fingerprint == list.assignee }
                DayChip(
                    label = assigned?.displayName?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.checklist_assign_add),
                    selected = list.assignee.isNotEmpty(),
                    onClick = { onAssign() },
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = adding,
                onValueChange = onAddingChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                // The Material field's own 56 dp minimum is a whole row on a
                // 320 dp panel; the compact shape keeps the height near 40 dp
                // without shrinking the text.
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(if (short) 6.dp else 8.dp),
                placeholder = { Text(stringResource(R.string.checklist_add_hint)) },
            )
            Spacer(Modifier.width(Spacing.s))
            TextButton(
                onClick = onAdd,
                enabled = adding.trim().isNotEmpty() && list.items.size < Checklist.MAX_ITEMS,
            ) { Text(stringResource(R.string.checklist_add)) }
            if (list.done) {
                TextButton(onClick = onReopen) {
                    Text(stringResource(R.string.checklist_reopen))
                }
            } else {
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.checklist_close))
                }
            }
        }
    }
}

/**
 * Picks an hour: 30-minute steps, 05:00 to 23:00.
 *
 * A wheel of every minute would be a phone control; this is a wall, where the
 * question is "morning or afternoon" and a half-hour is as precise as anyone
 * needs to say it with a finger. The current value is preselected and stays
 * selectable, so opening the picker and closing it changes nothing.
 */
/**
 * Picks who a list belongs to.
 *
 * "Nobody" is a real choice and always offered first, so assigning is
 * reversible from the same sheet it was made in — an assignment with no way
 * back would be a trap on a shared wall.
 *
 * The avatar is the member's own short string (emoji or letter) with a colour
 * dot from the shared palette, matching how the timeline labels members. That
 * the same colour means the same person everywhere is worth more than any
 * bespoke layout here.
 */
@Composable
private fun AssigneeDialog(
    members: List<com.monthbird.app.hub.model.MemberProfile>,
    current: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val dots = LocalAppPalette.current.feedDots
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.checklist_assign_pick)) },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier.heightIn(max = 260.dp),
            ) {
                item {
                    AssigneeRow(
                        label = stringResource(R.string.checklist_assign_none),
                        selected = current.isEmpty(),
                        dotColor = null,
                        onClick = { onPick("") },
                    )
                }
                items(members, key = { it.fingerprint }) { member ->
                    val color = dots.getOrNull(member.colorIndex.mod(dots.size.coerceAtLeast(1)))
                        ?: MaterialTheme.colorScheme.primary
                    AssigneeRow(
                        label = member.displayName.ifBlank { member.familyRole },
                        selected = current == member.fingerprint,
                        dotColor = color,
                        onClick = { onPick(member.fingerprint) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun AssigneeRow(
    label: String,
    selected: Boolean,
    dotColor: androidx.compose.ui.graphics.Color?,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(Spacing.tagRadius),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Touch.minTarget)
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
        ) {
            if (dotColor != null) {
                androidx.compose.foundation.Canvas(Modifier.size(10.dp)) {
                    drawCircle(dotColor)
                }
                Spacer(Modifier.width(Spacing.s))
            }
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun TimePickerDialog(
    title: String,
    initial: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    // Anchored on the initial hour so a value the grid does not offer (a minute
    // set by a controller) is still visible rather than silently skipped.
    val options = remember(initial) {
        val base = (initial / 30) * 30
        (base downTo 5 * 60 step 30).toList() + (base + 30..23 * 60 step 30).toList()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier.heightIn(max = 240.dp),
            ) {
                items(options) { minute ->
                    val selected = minute == (initial / 30) * 30
                    Surface(
                        shape = RoundedCornerShape(Spacing.tagRadius),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Touch.minTarget)
                            .clickable { onPick(minute) },
                    ) {
                        Text(
                            OccurrenceText.clock(minute),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun DayChip(label: String, selected: Boolean, onClick: () -> Unit) {    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.heightIn(min = 36.dp).clickable(onClick = onClick),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.xs),
        )
    }
}

@Composable
private fun NewChecklistDialog(onDismiss: () -> Unit, onPick: (Kind) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.checklist_new)) },
        text = {
            Column {
                // Kinds are starting points, not a closed set: the last one is a
                // plain empty list.
                Kind.entries.forEach { kind ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Touch.minTarget)
                            .clickable { onPick(kind) },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(kind.defaultTitle, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun RenameChecklistDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_wall)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(draft.trim()) },
                enabled = draft.trim().isNotEmpty(),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * Closing a task: what happens to the lines nobody ticked.
 *
 * This is the dialog the whole list/task model exists for. Guessing here — keep
 * them, delete them, carry them — would be wrong two times out of three, and
 * wrong in a way that loses something the user typed.
 */
@Composable
private fun CloseChecklistDialog(
    list: Checklist,
    onDismiss: () -> Unit,
    onConfirm: (Leftover) -> Unit,
) {
    val left = list.remaining
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.checklist_close)) },
        text = {
            Column {
                if (left.isEmpty()) {
                    Text(stringResource(R.string.checklist_close_all_done))
                } else {
                    Text(
                        stringResource(R.string.checklist_close_left, left.size),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(Spacing.s))
                    // Say what the leftovers are, not just how many: "鸡蛋" tells
                    // someone whether they care about this decision.
                    Text(
                        left.joinToString("、") { it.text },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(Spacing.m))
                    LeftoverChoice(
                        title = stringResource(R.string.checklist_left_keep),
                        desc = stringResource(R.string.checklist_left_keep_desc),
                    ) { onConfirm(Leftover.KEEP) }
                    LeftoverChoice(
                        title = stringResource(R.string.checklist_left_next),
                        desc = stringResource(R.string.checklist_left_next_desc),
                    ) { onConfirm(Leftover.NEXT_TIME) }
                    LeftoverChoice(
                        title = stringResource(R.string.checklist_left_delete),
                        desc = stringResource(R.string.checklist_left_delete_desc),
                    ) { onConfirm(Leftover.DELETE) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (left.isEmpty()) onConfirm(Leftover.KEEP) else onDismiss()
                },
            ) {
                Text(
                    stringResource(
                        if (left.isEmpty()) R.string.checklist_close else R.string.cancel
                    )
                )
            }
        },
    )
}

@Composable
private fun LeftoverChoice(title: String, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Touch.minTarget)
            .clickable(onClick = onClick)
            .padding(vertical = Spacing.xs),
    ) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EditItemDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.checklist_edit_item)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                // Clearing the text removes the item; the hint says so rather
                // than surprising someone after they empty the field.
                supportingText = { Text(stringResource(R.string.checklist_edit_empty_hint)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** "今天" / "明天" / "12/7" — short enough for a row hint on a 533 dp panel. */
private fun dueShort(day: LocalDate, today: LocalDate): String = when (day) {
    today -> "今天"
    today.plusDays(1) -> "明天"
    today.minusDays(1) -> "昨天"
    else -> day.format(DateTimeFormatter.ofPattern("M/d", Locale.getDefault()))
}
