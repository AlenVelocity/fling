package dev.fling.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.net.LinkState

/** The row at the top of every page: the name, and one thing on the right. */
@Composable
fun TopBar(right: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(start = 24.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label("Fling", Type.wordmark, colors.ink)
        // What is on the right gets all the room that is left, and keeps to
        // the right-hand edge of it.
        Box(Modifier.weight(1f).padding(start = 16.dp), contentAlignment = Alignment.CenterEnd) { right() }
    }
}

// ---- pairing -----------------------------------------------------------------------

/**
 * Six boxes for the code the PC is showing. The real text field is invisible
 * and sits on top of the boxes; the boxes only draw what was typed into it.
 */
@Composable
fun CodeEntryPage(vm: FlingViewModel, state: LinkState.EnteringCode) {
    var code by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val still = reducedMotion()

    // A wrong code clears the boxes and shakes them.
    val shake = remember { Animatable(0f) }
    LaunchedEffect(state.message) {
        if (state.message != null) {
            code = ""
            if (!still) {
                shake.animateTo(0f, keyframes {
                    durationMillis = 360
                    -16f at 50
                    14f at 120
                    -9f at 200
                    5f at 270
                })
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Column(Modifier.fillMaxSize()) {
        TopBar { QuietButton("Cancel") { vm.cancelPairing() } }

        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 24.dp)) {
            Label("Type the code showing on ${state.pcName}", Type.title, colors.ink)
            Spacer(Modifier.height(28.dp))

            Box(Modifier.graphicsLayer { translationX = shake.value }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(6) { index ->
                        // A wider gap in the middle, the way the PC groups the digits.
                        if (index == 3) Spacer(Modifier.width(8.dp))
                        val isNext = index == code.length
                        Box(
                            Modifier
                                .size(width = 44.dp, height = 58.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.card)
                                .then(if (isNext) Modifier.border(2.5.dp, colors.ink, RoundedCornerShape(14.dp)) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Label(code.getOrNull(index)?.toString() ?: "", Type.digit, colors.onCard)
                        }
                    }
                }

                BasicTextField(
                    value = code,
                    onValueChange = { typed ->
                        val digits = typed.filter(Char::isDigit).take(6)
                        code = digits
                        // The sixth digit sends the code; there is no button to find.
                        if (digits.length == 6) vm.submitCode(digits)
                    },
                    modifier = Modifier
                        .matchParentSize()
                        .focusRequester(focus)
                        .graphicsLayer { alpha = 0f }
                        .semantics { contentDescription = "Pairing code, six digits" },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    singleLine = true,
                    cursorBrush = SolidColor(colors.ink),
                )
            }

            Spacer(Modifier.height(18.dp))
            // The space is kept even without a message, so nothing jumps.
            Label(state.message ?: "", Type.small, colors.danger, modifier = Modifier.height(22.dp))
        }
    }
}

// ---- calibration -------------------------------------------------------------------

/** One page, repeated once per monitor: point at it, tap anywhere. */
@Composable
fun CalibrationPage(vm: FlingViewModel, step: Int) {
    val count = vm.displays.size
    // With several computers, say whose screen is meant.
    val where = screenName(step, count) + if (vm.severalLinked) " of ${vm.calibrating?.name ?: vm.targetName}" else ""
    Column(
        Modifier
            .fillMaxSize()
            // The whole page is the button: nobody should have to look down
            // at the phone to find it while aiming at a monitor.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.calibrationTap() }
            .semantics { contentDescription = "Tap anywhere when the phone points at the middle of $where" },
    ) {
        TopBar { QuietButton("Cancel") { vm.cancelCalibration() } }

        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 24.dp)) {
            Label("Point at the middle of $where, then tap.", Type.title, colors.ink)
            Spacer(Modifier.height(12.dp))
            Label(
                "A ring marks the spot. Point the top edge of the phone at it, like a remote.",
                Type.body, colors.inkSoft,
            )
            vm.calibrationError?.let {
                Spacer(Modifier.height(12.dp))
                Label(it, Type.small, colors.danger)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            DeskMap(
                displays = vm.displays,
                highlight = step,
                modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth(0.7f).height(150.dp),
                strokeWidth = 2.5f,
            )
        }

        Label(
            if (count > 1) "Screen ${step + 1} of $count. Tap anywhere." else "Tap anywhere.",
            Type.small, colors.inkSoft,
            modifier = Modifier.fillMaxWidth().padding(bottom = 28.dp),
            align = TextAlign.Center,
        )
    }
}

// ---- typing the PC's address ---------------------------------------------------------

/** For networks where a computer cannot be found automatically. */
@Composable
fun AddressEntry(onConnect: (String) -> Boolean, onCancel: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }

    val submit = {
        if (onConnect(address)) keyboard?.hide() else wrong = true
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Label(
            if (wrong) "That is not an address. It looks like 192.168.1.24:47800." else "The address is at the bottom of Fling's window on the computer.",
            Type.small, if (wrong) colors.danger else colors.inkSoft,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.card)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (address.isEmpty()) Label("192.168.1.24:47800", Type.body, colors.cardSoft)
                BasicTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        wrong = false
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Computer address" },
                    textStyle = Type.body.copy(color = colors.onCard),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    singleLine = true,
                    cursorBrush = SolidColor(colors.onCard),
                )
            }
            PrimaryButton("Connect") { submit() }
        }
        QuietButton("Cancel", onClick = onCancel)
    }
}
