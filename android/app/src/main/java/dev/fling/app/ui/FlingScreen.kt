package dev.fling.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.fling.app.Computer
import dev.fling.app.FlingConfig
import dev.fling.app.FlingViewModel
import dev.fling.app.Held
import dev.fling.app.net.LinkState

/**
 * The whole app is one screen that shows one of three pages:
 * the card in hand, the pairing code, or calibration.
 */
@Composable
fun FlingScreen(vm: FlingViewModel) {
    // Holding something means you are about to throw it. Do not let the
    // screen go to sleep in the middle of aiming.
    val view = LocalView.current
    val busy = vm.hand.isNotEmpty() || vm.grabbing
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    val page = when {
        vm.calibrationStep != null -> Page.Calibrate
        vm.pairing != null -> Page.Code
        else -> Page.Hand
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.field)
            // Stay clear of the status bar, the gesture bar, the camera
            // cut-out and the keyboard, on either screen of a Fold.
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        AnimatedContent(
            targetState = page,
            // The new page rises in; the old one is gone a little sooner.
            transitionSpec = {
                (fadeIn(tween(200, easing = EaseOut)) + scaleIn(tween(200, easing = EaseOut), initialScale = 0.98f)) togetherWith
                    fadeOut(tween(110))
            },
            label = "page",
        ) { shown ->
            when (shown) {
                Page.Calibrate -> vm.calibrationStep?.let { CalibrationPage(vm, it) }
                Page.Code -> (vm.pairing?.state as? LinkState.EnteringCode)?.let { CodeEntryPage(vm, it) }
                Page.Hand -> HandPage(vm)
            }
        }
    }
}

private enum class Page { Hand, Code, Calibrate }

@Composable
private fun HandPage(vm: FlingViewModel) {
    var typingAddress by remember { mutableStateOf(false) }
    val listed = vm.listed
    val unpaired = listed.filter { !it.isLinked }

    // Android's own file picker. What is chosen comes back as cards.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.onPicked(uris)
    }
    val pick = { picker.launch(arrayOf("*/*")) }

    Column(Modifier.fillMaxSize()) {
        TopBar {
            if (listed.size > 1) {
                // More than one computer: each gets a chip, and the one
                // things go to is outlined.
                ComputerChips(vm, listed)
            } else {
                val only = listed.firstOrNull()
                Label(
                    text = when {
                        only != null && only.isLinked -> only.name
                        only != null -> "Found ${only.name}"
                        else -> vm.reachingOutTo?.let { "Connecting to $it" } ?: "Looking for your computer"
                    },
                    style = Type.small,
                    color = colors.inkSoft,
                    modifier = Modifier.padding(end = 12.dp),
                    maxLines = 1,
                )
            }
        }

        Hand(vm, onPick = pick, modifier = Modifier.weight(1f).fillMaxWidth())

        MessageLine(vm)
        CardActions(vm)

        Box(
            // Room above keeps the row of card actions from touching the map.
            Modifier.fillMaxWidth().heightIn(min = 148.dp).padding(top = 12.dp, bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                typingAddress -> AddressEntry(
                    onConnect = { address -> vm.connectTo(address).also { ok -> if (ok) typingAddress = false } },
                    onCancel = { typingAddress = false },
                )

                vm.target != null -> LinkedControls(vm, onAdd = { typingAddress = true })

                unpaired.isNotEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    unpaired.firstNotNullOfOrNull { (it.state as? LinkState.NeedsPairing)?.message }?.let {
                        Label(it, Type.small, colors.danger, align = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                    }
                    // One filled button per screen: the first computer found
                    // gets it, any other an outline.
                    unpaired.forEachIndexed { index, computer ->
                        if (index == 0) {
                            PrimaryButton("Pair with ${computer.name}") { vm.startPairing(computer) }
                        } else {
                            Spacer(Modifier.height(8.dp))
                            OutlineButton("Pair with ${computer.name}", compact = true) { vm.startPairing(computer) }
                        }
                    }
                }

                else -> Column(Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Label(
                        "Open Fling on your computer. Both need to be on the same Wi-Fi.",
                        Type.small, colors.inkSoft, align = TextAlign.Center,
                    )
                    QuietButton("Type the computer's address") { typingAddress = true }
                }
            }
        }
    }
}

/**
 * The computers this phone knows, as a row of chips at the top right. The
 * outlined one is where things go. Tapping another aims at it instead, and
 * tapping one that is not paired yet starts pairing. With motion on, the
 * outline also follows the phone as it is pointed from one to the other.
 */
@Composable
private fun ComputerChips(vm: FlingViewModel, listed: List<Computer>) {
    Row(
        // Scrolls when the names do not fit, starting from the right-hand end.
        Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true).padding(end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (computer in listed) {
            val chosen = computer === vm.target
            val linked = computer.isLinked
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .pressable { vm.choose(computer) }
                    .height(40.dp)
                    .widthIn(max = 176.dp)
                    .clip(shape)
                    .then(if (chosen) Modifier.border(2.dp, colors.ink, shape) else Modifier.background(colors.fieldSunk))
                    .padding(horizontal = 12.dp)
                    .semantics {
                        selected = chosen
                        contentDescription = when {
                            chosen -> "${computer.name}, things go here"
                            linked -> "Send things to ${computer.name}"
                            else -> "Pair with ${computer.name}"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Label(
                    if (linked) computer.name else "Pair ${computer.name}",
                    Type.small,
                    if (chosen) colors.ink else colors.inkSoft,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * One line under the card. A notice ("Landed on ALEN-PC") takes it over for
 * a few seconds; otherwise it says what can be done right now.
 */
@Composable
private fun MessageLine(vm: FlingViewModel) {
    val linked = vm.target != null
    val holding = vm.hand.isNotEmpty()
    val name = vm.targetName
    // With one computer there is no need to say where things go.
    val several = vm.severalLinked
    val text = when {
        // While the Grab button is down this line is the only feedback on
        // the phone, so nothing else may take it over.
        vm.grabbing -> grabLine(vm)
        vm.notice != null -> vm.notice!!
        !linked || vm.reaching -> ""
        FlingConfig.SHOW_TUNING_READOUT && vm.motionOn -> vm.tuning
        !vm.motionOn && holding && several -> "Tap Send. It goes to $name, where the dot is on the map."
        !vm.motionOn && holding -> "Tap Send. The dot on the map is where it lands."
        !vm.motionOn -> "Hold Grab and slide your thumb to pick something on $name's screen."
        !vm.sensorsAvailable && holding -> "This phone has no motion sensors. Swipe the card up to throw."
        holding && vm.calibrated && several -> "Flick to throw it at $name."
        holding && vm.calibrated -> "Flick to throw."
        holding && several -> "Flick to throw it at $name. It lands mid-screen until you calibrate."
        holding -> "Flick to throw. It lands mid-screen until you calibrate."
        vm.calibrated -> "Yank toward you for $name's clipboard, or hold Grab and point at its screen."
        else -> "Yank toward you for $name's clipboard, or hold Grab to pick from its screen."
    }
    AnimatedContent(
        targetState = text,
        // The old line is gone before the new one appears, so two sentences
        // are never readable on top of each other.
        transitionSpec = { fadeIn(tween(160, delayMillis = 90)) togetherWith fadeOut(tween(90)) },
        // The tuning readout is three short lines; everything else is one or two.
        modifier = Modifier.fillMaxWidth().height(if (FlingConfig.SHOW_TUNING_READOUT) 62.dp else 48.dp).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
        label = "message",
    ) { line ->
        val readout = FlingConfig.SHOW_TUNING_READOUT && line == vm.tuning
        Label(
            line,
            if (readout) Type.tiny else Type.small,
            colors.inkSoft,
            modifier = Modifier.fillMaxWidth(),
            align = TextAlign.Center,
            maxLines = if (readout) 3 else 2,
        )
    }
}

/** What letting go of the Grab button would do, in words. */
private fun grabLine(vm: FlingViewModel): String {
    if (vm.grabOffDesk) return "Pointing away from ${vm.targetName}. Let go to cancel."
    val target = vm.grabTarget
    val named = target?.label?.takeIf { it.isNotBlank() }
    return when (target?.kind) {
        "region" -> "Let go to take what is in the box."
        "link" -> "${named ?: "A link"}. Let go to open it here."
        "file" -> "${named ?: "A file"}. Let go to take it."
        "image" -> "A picture. Let go to take it."
        "window" -> "${named ?: "A window"}. Let go for a screenshot of it."
        "screen" -> "Let go for a screenshot of that screen."
        else -> if (vm.grabByPointing) "Point at something. Slide your thumb to draw a box."
        else "Slide your thumb to move the marker."
    }
}

/** What can be done with the top card, or with an empty hand. */
@Composable
private fun CardActions(vm: FlingViewModel) {
    val top = vm.hand.firstOrNull()
    val linked = vm.target != null
    Row(
        Modifier.fillMaxWidth().height(56.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (top == null) {
            if (vm.reaching || vm.grabbing || vm.departing.isNotEmpty()) return@Row
            // Without motion there is no yank, so the clipboard gets a button.
            if (linked && !vm.motionOn) OutlineButton("Pull clipboard", compact = true) { vm.pull() }
            QuietButton("Paste from this phone") { vm.pasteFromPhone() }
            return@Row
        }

        // With motion off, or on a phone without the sensors, Send is the
        // throw. It is then the one filled button, and the rest step back.
        val send = !vm.motionOn || !vm.sensorsAvailable
        if (send) PrimaryButton("Send", compact = true) { vm.throwByButton() }

        // Something pulled from a computer is not on the phone yet: open it,
        // keep it, or pass it on.
        if (top.fromPc) {
            val label = if (top is Held.Link) "Open" else "Save"
            val act = { if (top is Held.Link) vm.open(top) else vm.save(top) }
            if (send) {
                OutlineButton(label, compact = true, onClick = act)
                QuietButton("Share") { vm.share(top) }
            } else {
                PrimaryButton(label, compact = true, onClick = act)
                OutlineButton("Share", compact = true) { vm.share(top) }
            }
        }
        QuietButton("Put down") { vm.putDown(top) }
    }
}

/**
 * The bottom of the screen once linked: where things land, the Grab button
 * when the hand is free, the switch between motion and buttons, and the way
 * to add a computer the network search did not find.
 */
@Composable
private fun LinkedControls(vm: FlingViewModel, onAdd: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (vm.motionOn) AimPill(vm) else SpotPicker(vm)
            if (vm.hand.isEmpty() && vm.departing.isEmpty()) GrabButton(vm)
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuietButton(if (vm.motionOn) "Use buttons instead" else "Use motion instead") { vm.useMotion(!vm.motionOn) }
            QuietButton("Add a computer", onClick = onAdd)
        }
    }
}

/**
 * The always-visible recalibrate control. The little map of the monitors
 * shows where the phone is aiming, so drift is visible right where the fix is.
 */
@Composable
private fun AimPill(vm: FlingViewModel) {
    val label = if (vm.calibrated) "Recalibrate" else "Calibrate"
    Row(
        Modifier
            .pressable { vm.startCalibration() }
            .height(52.dp)
            .clip(CircleShape)
            .background(colors.fieldSunk)
            .padding(start = 16.dp, end = 20.dp)
            .semantics { contentDescription = "$label the aim at ${vm.targetName}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeskMap(
            displays = vm.displays,
            aim = if (vm.calibrated) vm.aimOnDesk else null,
            modifier = Modifier.size(width = 58.dp, height = 30.dp),
            strokeWidth = 1.5f,
        )
        Spacer(Modifier.width(12.dp))
        Label(label, Type.label, colors.ink, maxLines = 1)
    }
}

/**
 * With motion off: the map of the monitors, larger, as something to touch.
 * A tap or a drag on it sets where throws land and where a grab starts.
 */
@Composable
private fun SpotPicker(vm: FlingViewModel) {
    val displays = vm.displays
    Box(
        Modifier
            .size(width = 168.dp, height = 76.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.fieldSunk)
            .pointerInput(displays) {
                if (displays.isEmpty()) return@pointerInput
                // The same fit the drawing below uses, so a touch lands
                // exactly on what is drawn under it.
                val inset = MAP_INSET.toPx()
                val fit = DeskFit(displays, size.width - 2 * inset, size.height - 2 * inset, MAP_STROKE.dp.toPx())
                awaitEachGesture {
                    val down = awaitFirstDown()
                    vm.chooseSpot(fit.toDesk(down.position - androidx.compose.ui.geometry.Offset(inset, inset)))
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        vm.chooseSpot(fit.toDesk(change.position - androidx.compose.ui.geometry.Offset(inset, inset)))
                        change.consume()
                    }
                }
            }
            .semantics { contentDescription = "Map of ${vm.targetName}'s screens. Touch it to choose where things land." },
        contentAlignment = Alignment.Center,
    ) {
        DeskMap(
            displays = displays,
            aim = vm.aimOnDesk,
            modifier = Modifier.fillMaxSize().padding(MAP_INSET),
            strokeWidth = MAP_STROKE,
        )
    }
}

private val MAP_INSET = 10.dp
private const val MAP_STROKE = 1.5f

/**
 * Hold it, pick something on the computer's screen, let go.
 *
 * It is not an ordinary button: the press, every movement of the thumb
 * while it is down, and the release each mean something, so it listens to
 * the touch directly. For a screen reader it is still a plain button, and
 * activating it takes what is under the marker.
 */
@Composable
private fun GrabButton(vm: FlingViewModel) {
    val scale by animateFloatAsState(
        targetValue = if (vm.grabbing) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 900f),
        label = "grab press",
    )
    // Leaving the screen mid-hold (a fold, a page change) ends the grab.
    DisposableEffect(Unit) {
        onDispose { vm.grabCancel() }
    }
    Box(
        Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (!vm.grabStart()) return@awaitEachGesture
                    var lifted = false
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            lifted = true
                            break
                        }
                        val slid = change.position - down.position
                        vm.grabDrag(slid.x / density, slid.y / density)
                        change.consume()
                    }
                    if (lifted) vm.grabRelease() else vm.grabCancel()
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Grab from ${vm.targetName}'s screen. Hold, then let go on what you want."
                onClick(label = "take what is under the marker") {
                    if (vm.grabStart()) vm.grabRelease()
                    true
                }
            }
            .defaultMinSize(minHeight = 52.dp)
            .clip(CircleShape)
            .background(colors.ink)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label("Grab", Type.label, colors.field, maxLines = 1)
    }
}
