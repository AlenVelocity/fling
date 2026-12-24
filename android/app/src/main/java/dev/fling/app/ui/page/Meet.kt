package dev.fling.app.ui.page

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.fling.app.Computer
import dev.fling.app.FlingViewModel
import dev.fling.app.net.LinkState
import dev.fling.app.ui.colors
import dev.fling.app.ui.pressable
import dev.fling.app.ui.reducedMotion
import kotlinx.coroutines.delay

// The way from a computer nobody knows to one that things can be thrown at.

@Composable
internal fun Meet(vm: FlingViewModel, fit: Fit, go: (Page?) -> Unit, back: (() -> Unit)?, close: () -> Unit) {
    val found = vm.listed.filter { it.state is LinkState.NeedsPairing || it.state is LinkState.EnteringCode }
    LaunchedEffect(vm.pairing) { if (vm.pairing != null) go(Page.Pair) }
    // Whatever is done next, it has been read.
    DisposableEffect(Unit) { onDispose { vm.computers.forEach { it.refusal = null } } }
    MeetPage(
        fit, first = vm.computers.none(vm::isKnown), found.map { it.name },
        // Why the last try ended, when it did. The computer has hung up then, and may not be back yet.
        note = vm.listed.firstNotNullOfOrNull { it.refusal ?: (it.state as? LinkState.Outdated)?.words },
        onPair = { vm.startPairing(found[it]) }, onAddress = { go(Page.Address) }, back = back, close = close,
    )
}

@Composable
internal fun MeetPage(
    fit: Fit,
    first: Boolean,
    found: List<String>,
    note: String? = null,
    onPair: (Int) -> Unit = {},
    onAddress: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    var chosen by remember { mutableStateOf<String?>(null) }
    val at = found.indexOf(chosen).coerceAtLeast(0)
    Sheet(
        fit, if (first) "Meet Fling" else "Add computer", close, back,
        middle = {
            if (found.size < 2) Met(fit, found.firstOrNull()) else for ((i, name) in found.withIndex()) Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).pressable(role = Role.RadioButton) { chosen = name }.semantics { selected = i == at },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Named(name, Type.name(), Modifier.weight(1f))
                if (i == at) Sign(Signs.Check, 24.dp, colors.ink, thick = 2.6f)
            }
        },
        foot = {
            Quiet("Enter address", onClick = onAddress)
            if (found.isNotEmpty()) {
                Gap(10.dp)
                Strong("Pair") { onPair(at) }
            }
        },
    ) { Copy(note ?: if (found.isEmpty()) "Open Fling on a computer on this Wi‑Fi." else "Found on this Wi‑Fi.", Modifier.padding(top = 10.dp)) }
}

/**
 * The computer that answered, with its name on the monitor. Until one does,
 * there is a place for it, and its stitches run for as long as Fling looks.
 */
@Composable
private fun Met(fit: Fit, name: String?) {
    val still = reducedMotion()
    val lit by animateFloatAsState(if (name != null) 1f else 0f, if (still) snap() else tween(180), label = "met")
    val run = if (still || name != null) null else rememberInfiniteTransition(label = "looking")
        .animateFloat(1f, 0f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Restart), label = "looking")
    val ink = colors.ink
    val soft = colors.soft
    val wide = minOf(232f, fit.wide)
    Box(
        Modifier.size(wide.dp, (wide / 1.6f + 14).dp).drawBehind {
            val high = size.width / 1.6f
            val round = CornerRadius(8 * density)
            val thick = 2.5f * density
            if (lit < 1) drawRoundRect(
                soft.copy(alpha = 1 - lit), Offset(thick / 2, thick / 2), Size(size.width - thick, high - thick), round,
                Stroke(thick, pathEffect = PathEffect.dashPathEffect(floatArrayOf(9 * density, 6 * density), (run?.value ?: 0f) * 15 * density)),
            )
            if (lit > 0) drawRoundRect(ink.copy(alpha = lit), Offset.Zero, Size(size.width, high), round)
            drawRoundRect(if (lit > .5f) ink else soft, Offset(size.width / 2 - 31 * density, high + 6 * density), Size(62 * density, 4 * density), CornerRadius(2 * density))
        }.padding(start = 16.dp, end = 16.dp, bottom = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center,
    ) {
        if (name == null) BasicText("Looking for it", style = Type.name().copy(color = soft))
        else Fitted(name, 30f, 15f, style = Type.large().copy(color = colors.front))
    }
}

// ---- its address ----

@Composable
internal fun Address(vm: FlingViewModel, fit: Fit, go: (Page?) -> Unit, back: (() -> Unit)?, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    // The one that was asked, until it is known who it is.
    var asked by remember { mutableStateOf<Computer?>(null) }
    // One that turns out to be known by another address goes on as that one.
    val on = asked?.let { one -> if (one in vm.computers) one else vm.computers.firstOrNull { it.id.isNotEmpty() && it.id == one.id } ?: one }
    LaunchedEffect(on?.state, on?.failures) {
        when {
            on == null -> {}
            on.isLinked -> {
                vm.choose(on)
                go(null)
            }
            on.state is LinkState.Outdated -> {
                wrong = (on.state as LinkState.Outdated).words
                asked = null
            }
            on.refusal != null -> {
                wrong = on.refusal
                asked = null
            }
            on.state is LinkState.NeedsPairing -> vm.startPairing(on)
            on.state is LinkState.EnteringCode -> go(Page.Pair)
            on.failures > 0 -> {
                wrong = "Nothing answers there."
                asked = null
            }
        }
    }
    AddressPage(
        fit, text, wrong, waiting = on != null,
        onText = {
            text = it
            wrong = null
        },
        onConnect = {
            vm.computers.forEach { it.refusal = null }
            asked = vm.connectTo(text)
            wrong = if (asked != null) null else if (text.isBlank()) "Enter an address." else "It looks like 192.168.1.24:47800."
        },
        back = back, close = close,
    )
}

@Composable
internal fun AddressPage(
    fit: Fit,
    text: String,
    wrong: String?,
    waiting: Boolean,
    onText: (String) -> Unit = {},
    onConnect: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Sheet(
        fit, "Address", close, back,
        foot = { Strong(if (waiting) "Connecting" else "Connect", enabled = !waiting, onClick = onConnect) },
    ) {
        Copy(
            wrong ?: "Use the address in your computer’s Fling menu.",
            // The same place for a short one, or the field would jump.
            Modifier.padding(top = 10.dp, bottom = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }, minLines = 2,
        )
        val letters = type(if (fit.small) 21f else 25f, 30f, 700, PRINT, -.02f)
        BasicTextField(
            text, onText,
            Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Address" },
            textStyle = letters, singleLine = true, cursorBrush = SolidColor(PRINT),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onConnect() }),
        ) { field ->
            Box(Modifier.background(colors.paper, RoundedCornerShape(6.dp)).padding(horizontal = 18.dp, vertical = 19.dp)) {
                if (text.isEmpty()) BasicText("192.168.1.24:47800", style = letters.copy(color = PRINT.copy(alpha = .42f)), maxLines = 1)
                field()
            }
        }
    }
}

// ---- its six digits ----

@Composable
internal fun Pair(vm: FlingViewModel, fit: Fit, go: (Page?) -> Unit, back: (() -> Unit)?, close: () -> Unit) {
    val now = vm.pairing
    var on by remember { mutableStateOf(now) }
    if (now != null) on = now
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    var paired by remember { mutableStateOf(false) }

    // Leaving it takes the code down on the computer too.
    DisposableEffect(Unit) { onDispose { if (vm.pairing != null) vm.cancelPairing() } }
    LaunchedEffect(now) {
        val one = on
        if (now != null) return@LaunchedEffect
        if (one?.isLinked != true) return@LaunchedEffect go(Page.Meet)
        paired = true
        vm.choose(one)
        delay(750)
        go(if (vm.motionOn && vm.sensorsAvailable && one.displays.isNotEmpty() && !one.calibrated) Page.Aim else null)
    }
    val said = (now?.state as? LinkState.EnteringCode)?.message
    LaunchedEffect(said) {
        if (said == null) return@LaunchedEffect
        wrong = said
        // Long enough to see which digits they were.
        delay(420)
        code = ""
    }
    LaunchedEffect(code) {
        if (code.length < 6) return@LaunchedEffect
        // The last digit is seen before anything happens.
        delay(160)
        vm.submitCode(code)
    }
    PairPage(fit, code, wrong, paired, on?.name.orEmpty(), { if (code.length < 6 && !paired) { code += it; wrong = null } }, { code = code.dropLast(1) }, back, close)
}

@Composable
internal fun PairPage(
    fit: Fit,
    code: String,
    wrong: String?,
    paired: Boolean,
    name: String,
    onDigit: (Char) -> Unit = {},
    onDelete: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    Sheet(
        fit, if (paired) "Paired" else "Pair", close, back,
        middle = { Slips(fit, code, wrong != null, paired) },
        foot = { Keys(fit, onDigit, onDelete) },
    ) {
        Copy(
            when {
                paired -> "$name is yours now."
                wrong != null -> "Wrong code. Try again."
                else -> "Enter the six digits on your computer."
            },
            Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Six slips of paper. A digit is printed on the next one, which gives under it. */
@Composable
private fun Slips(fit: Fit, code: String, wrong: Boolean, paired: Boolean) {
    val still = reducedMotion()
    val shake = remember { Animatable(0f) }
    LaunchedEffect(wrong) { if (wrong && !still) shake.animateTo(0f, spring(.22f, 900f), initialVelocity = 900f) }
    val gap = if (fit.small) 5f else 7f
    val w = minOf(50f, (fit.wide - 5 * gap) / 6)
    Row(
        Modifier.graphicsLayer { translationX = shake.value * density }.clearAndSetSemantics {
            contentDescription = if (code.isEmpty()) "No digit yet" else code.toList().joinToString(" ")
            liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(gap.dp),
    ) {
        for (i in 0 until 6) {
            val digit = code.getOrNull(i)
            val hop = remember { Animatable(0f) }
            // Pressed down by the digit, and all of them in turn when it was the right code.
            LaunchedEffect(digit != null) { if (digit != null && !still) hop.animateTo(0f, spring(.42f, 700f), initialVelocity = 190f) }
            LaunchedEffect(paired) {
                if (!paired || still) return@LaunchedEffect
                delay(i * 45L)
                hop.animateTo(0f, spring(.4f, 420f), initialVelocity = -420f)
            }
            Box(
                Modifier.graphicsLayer {
                    rotationZ = if (i % 2 == 0) -2f else 3f
                    translationY = hop.value * density
                }.size(w.dp, (w * 1.24f).dp).background(colors.paper, RoundedCornerShape(3.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (digit != null) BasicText(digit.toString(), style = with(androidx.compose.ui.platform.LocalDensity.current) {
                    // It has to stay on its slip however large the letters are.
                    type(1f, 1f, 800, PRINT, -.02f).copy(fontSize = (w * .88f).dp.toSp(), lineHeight = (w * .9f).dp.toSp())
                })
            }
        }
    }
}

@Composable
private fun Keys(fit: Fit, onDigit: (Char) -> Unit, onDelete: () -> Unit) {
    Column(Modifier.widthIn(max = 380.dp)) {
        for (row in listOf("123", "456", "789", " 0<")) Row(Modifier.fillMaxWidth()) {
            for (key in row) {
                if (key == ' ') Box(Modifier.weight(1f)) else Key(fit, key, Modifier.weight(1f)) { if (key == '<') onDelete() else onDigit(key) }
            }
        }
    }
}

@Composable
private fun Key(fit: Fit, key: Char, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(fit.key.dp).pressable(onClick = onClick).semantics { if (key == '<') contentDescription = "Delete" },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            if (key == '<') "Del" else key.toString(),
            style = (if (key == '<') Type.word() else type(30f, 34f, 700, colors.ink)).copy(textAlign = TextAlign.Center), maxLines = 1,
        )
    }
}
