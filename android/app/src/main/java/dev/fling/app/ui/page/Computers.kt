package dev.fling.app.ui.page

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fling.app.Computer
import dev.fling.app.FlingViewModel
import dev.fling.app.Standing
import dev.fling.app.motion.DeskPoint
import dev.fling.app.net.PcDisplay
import dev.fling.app.ui.colors
import dev.fling.app.ui.note
import dev.fling.app.ui.pressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A computer, as far as a page shows it. */
internal data class Shown(
    val id: String,
    val name: String,
    val standing: Standing,
    val screens: List<PcDisplay> = emptyList(),
    val spot: DeskPoint? = null,
    val chosen: Boolean = false,
)

internal fun FlingViewModel.shown(computer: Computer) = Shown(
    computer.id, computer.name, standing(computer), computer.displays,
    // Where things land by themselves is only known without the phone's help.
    if (computer === target) aimOnDesk ?: computer.spot() else computer.spot(), computer === facing,
)

@Composable
internal fun Computers(vm: FlingViewModel, fit: Fit, go: (Page?) -> Unit, close: () -> Unit) {
    val mine = vm.listed.filter { vm.isKnown(it) || it.isLinked }
    val scope = rememberCoroutineScope()
    val now = vm.target
    ComputersPage(
        fit, mine.map(vm::shown), buttons = !vm.motionOn, dark = vm.dark,
        aim = when {
            now == null || now.displays.isEmpty() || !vm.motionOn || !vm.sensorsAvailable -> null
            now.calibrated -> "Aim again"
            else -> "Aim at your screens"
        },
        onChoose = { i ->
            vm.choose(mine[i])
            // The check mark is seen to move before the lip comes down.
            scope.launch {
                delay(170)
                close()
            }
        },
        onMore = { go(Page.Machine(it.id)) },
        onAdd = { go(Page.Meet) },
        onAim = { go(Page.Aim) },
        onSpot = vm::chooseSpot,
        onButtons = { vm.useMotion(!it) },
        onDark = vm::goDark,
        update = vm.update?.version, onUpdate = { go(Page.Update) },
        close = close,
    )
}

@Composable
internal fun ComputersPage(
    fit: Fit,
    computers: List<Shown>,
    buttons: Boolean,
    dark: Boolean,
    aim: String?,
    onChoose: (Int) -> Unit = {},
    onMore: (Shown) -> Unit = {},
    onAdd: () -> Unit = {},
    onAim: () -> Unit = {},
    onSpot: (DeskPoint) -> Unit = {},
    onButtons: (Boolean) -> Unit = {},
    onDark: (Boolean) -> Unit = {},
    /** The version of a newer Fling, also when it was put off. */
    update: String? = null,
    onUpdate: () -> Unit = {},
    close: () -> Unit = {},
) {
    Sheet(
        fit, "Computers", close,
        foot = {
            Setting("Buttons only", listOf("Off", "On"), buttons, onButtons)
            Setting("Theme", listOf("Yellow", "Dark"), dark, onDark)
            if (update != null) Newer(update, onUpdate)
        },
    ) {
        Gap(if (fit.low) 4.dp else 12.dp)
        // All names begin at the same place, as far in as the widest desk needs, and are as large as the longest allows.
        val desk = computers.maxOfOrNull { deskWidth(it.screens, fit) } ?: 0f
        val name = Type.name()
        val measurer = rememberTextMeasurer(0)
        val density = LocalDensity.current
        val size = remember(computers.map { it.name to it.chosen }, desk, fit) {
            generateSequence(21f) { it - 1 }.takeWhile { it > SMALL }.firstOrNull { size ->
                computers.all {
                    val room = fit.wide - desk - TO_NAME - 36 - if (it.chosen) 28 else 0
                    measurer.measure(it.name, name.copy(fontSize = size.sp), softWrap = false, maxLines = 1).size.width <= room * density.density
                }
            } ?: SMALL
        }
        computers.forEachIndexed { i, one -> Entry(one, fit, desk, size, { onChoose(i) }, { onMore(one) }) }
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Quiet("Add computer", onClick = onAdd)
            if (aim != null) Quiet(aim, onClick = onAim)
        }
        val chosen = computers.firstOrNull { it.chosen && it.standing == Standing.Ready && it.screens.isNotEmpty() }
        if (buttons && chosen != null) Spot(fit, chosen, onSpot)
    }
}

/** From the desk to the name beside it, in dp, and the smallest a name is before it is cut. */
private const val TO_NAME = 14
private const val SMALL = 17f

/** Side by side they may be wider, and one by itself is not to look larger than two. */
private fun deskWidth(screens: List<PcDisplay>, fit: Fit) =
    minOf((if (screens.size > 1) 101f else 72f) * if (fit.small) .8f else 1f, 47f * shapeOf(screens))

/** With the phone on the table, a finger says where things land. */
@Composable
private fun ColumnScope.Spot(fit: Fit, one: Shown, onSpot: (DeskPoint) -> Unit) {
    Copy("Tap a screen to set the landing spot.", Modifier.padding(top = 22.dp, bottom = 14.dp).align(Alignment.CenterHorizontally), center = true)
    Screens(
        one.screens, on = true, large = true, spot = one.spot, onTouch = onSpot,
        modifier = Modifier.align(Alignment.CenterHorizontally).desk(one.screens, minOf(300f, fit.wide), 150f)
            .spoken(one.name, one.screens, "Land on", onSpot),
    )
}

@Composable
private fun Entry(one: Shown, fit: Fit, desk: Float, size: Float, onChoose: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).pressable(role = Role.RadioButton, onClick = onChoose).semantics(mergeDescendants = true) { selected = one.chosen }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val wide = deskWidth(one.screens, fit)
            Box(Modifier.size(desk.dp, 56.dp), contentAlignment = Alignment.CenterStart) {
                Screens(
                    one.screens, on = one.standing == Standing.Ready, spot = one.spot.takeIf { one.chosen },
                    modifier = Modifier.size(wide.dp, (wide / shapeOf(one.screens) + 7).dp),
                )
            }
            Column(Modifier.weight(1f).padding(start = TO_NAME.dp)) {
                Named(one.name, Type.name().copy(fontSize = size.sp))
                BasicText(one.standing.note, Modifier.padding(top = 1.dp), style = Type.note())
            }
        }
        if (one.chosen) Sign(Signs.Check, 24.dp, colors.ink, Modifier.padding(start = 4.dp), thick = 2.6f)
        Way(Signs.More, "More about ${one.name}", onMore, Modifier.hang(end = 12.dp))
    }
}

@Composable
private fun Setting(name: String, words: List<String>, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp)
            .toggleable(on, remember { MutableInteractionSource() }, null, role = Role.Switch, onValueChange = onChange)
            .clearAndSetSemantics {
                contentDescription = name
                stateDescription = words[if (on) 1 else 0]
                role = Role.Switch
                onClick("Change") {
                    onChange(!on)
                    true
                }
            },
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(name, style = Type.name().copy(fontWeight = FontWeight(700)))
        Turning(words, if (on) 1 else 0, Type.name().copy(fontWeight = FontWeight(700)))
    }
}

/** Looks like a setting, and opens a page. */
@Composable
private fun Newer(version: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).pressable(onClick = onClick).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = Type.name().copy(fontWeight = FontWeight(700))
        BasicText("Fling", style = style)
        BasicText("$version is out", Modifier.stitched(colors.stitch), style = style, maxLines = 1)
    }
}

// ---- one of them ----

@Composable
internal fun Machine(vm: FlingViewModel, id: String, fit: Fit, go: (Page?) -> Unit, back: (() -> Unit)?, close: () -> Unit) {
    val computer = vm.computers.firstOrNull { it.id == id }
    // While the page goes down there may be nothing to show any more.
    var last by remember { mutableStateOf(computer?.let(vm::shown)) }
    if (computer != null) last = vm.shown(computer)
    val one = last ?: return
    MachinePage(fit, one, back, close) {
        computer?.let(vm::forgetForGood)
        go(if (vm.listed.any(vm::isKnown)) Page.Computers else Page.Meet)
    }
}

@Composable
internal fun MachinePage(fit: Fit, one: Shown, back: (() -> Unit)?, close: () -> Unit, onForget: () -> Unit) {
    // It asks once, in place, and only for a moment.
    var sure by remember { mutableStateOf(false) }
    if (sure) LaunchedEffect(Unit) {
        delay(3000)
        sure = false
    }
    Sheet(
        fit, one.name, close, back, name = true,
        middle = {
            Screens(
                one.screens, on = one.standing == Standing.Ready, large = true, spot = one.spot.takeIf { one.chosen },
                modifier = Modifier.desk(one.screens, minOf(300f, fit.wide), 190f),
            )
            BasicText(one.standing.note, Modifier.padding(top = 14.dp), style = Type.note())
        },
        foot = { Mild(if (sure) "Forget it for good" else "Forget computer") { if (sure) onForget() else sure = true } },
    )
}
