package dev.fling.app.ui.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.share.ShareIntake
import dev.fling.app.ui.colors

/** A sheet of paper to write on. What is written is in the hand next. */
@Composable
internal fun Write(vm: FlingViewModel, fit: Fit, back: (() -> Unit)?, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    WritePage(fit, text, { text = it }, {
        ShareIntake.textOrLink(text)?.let {
            vm.onShared(listOf(it))
            close()
        }
    }, back, close)
}

@Composable
internal fun WritePage(
    fit: Fit,
    text: String,
    onText: (String) -> Unit = {},
    onTake: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Sheet(
        fit, "Write", close, back,
        foot = {
            if (text.isBlank()) Mild("Take it", enabled = false) {} else Strong("Take it", onClick = onTake)
        },
    ) {
        val letters = type(21f, 28f, 600, PRINT, -.01f)
        BasicTextField(
            text, onText,
            Modifier.padding(top = 12.dp).fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Text or link" },
            textStyle = letters, cursorBrush = SolidColor(PRINT),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        ) { field ->
            Box(Modifier.heightIn(min = 168.dp).background(colors.paper, RoundedCornerShape(6.dp)).padding(horizontal = 18.dp, vertical = 16.dp)) {
                if (text.isEmpty()) BasicText("Text or link", style = letters.copy(color = PRINT.copy(alpha = .42f)))
                field()
            }
        }
    }
}
