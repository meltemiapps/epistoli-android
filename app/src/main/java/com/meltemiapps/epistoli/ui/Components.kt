package com.meltemiapps.epistoli.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meltemiapps.epistoli.core.Contact
import com.meltemiapps.epistoli.core.Text as CoreText
import com.meltemiapps.epistoli.crypto.Fingerprint
import com.meltemiapps.epistoli.keys.Passphrase

val Semi = FontWeight.SemiBold

@Composable
fun Text(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 16.sp, weight: FontWeight = FontWeight.Normal, color: Color = Color.White,
    alpha: Float = 1f, align: TextAlign = TextAlign.Unspecified, mono: Boolean = false, maxLines: Int = Int.MAX_VALUE, spacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = size * 1.32f, overflow: TextOverflow = TextOverflow.Ellipsis,
) = BasicText(text, modifier, TextStyle(color = color.copy(alpha = color.alpha * alpha), fontSize = size, fontWeight = weight, textAlign = align,
    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default, letterSpacing = spacing, lineHeight = lineHeight), overflow = overflow, maxLines = maxLines)

@Composable
fun Caption(text: String, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Unspecified) = Text(text, modifier, size = 12.sp, alpha = 0.88f, align = align)

fun Modifier.tap(label: String? = null, enabled: Boolean = true, onClick: () -> Unit) = clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)

@Composable
fun Card(modifier: Modifier = Modifier, spacing: Dp = 12.dp, padding: Dp = 16.dp, radius: Dp = 26.dp, align: Alignment.Horizontal = Alignment.Start, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().glass(radius).padding(padding), Arrangement.spacedBy(spacing), align, content)

@Composable
fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.18f)))

enum class ButtonKind { ACCENT, SOFT, DESTRUCTIVE }

@Composable
fun Button(text: String, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.ACCENT, height: Dp = if (kind == ButtonKind.ACCENT) 50.dp else 46.dp,
           icon: Icon? = null, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(if (kind == ButtonKind.ACCENT) 18.dp else 16.dp)
    val surface = when (kind) {
        ButtonKind.ACCENT -> Modifier.clip(shape).background(LocalAppearance.current.accentFill)
        ButtonKind.SOFT -> Modifier.glass(16.dp, Glass.NESTED)
        ButtonKind.DESTRUCTIVE -> Modifier.clip(shape).background(Color(179, 38, 30).copy(alpha = if (pressed) 0.5f else 0.35f)).border(1.dp, Color(255, 140, 130).copy(alpha = 0.7f), shape)
    }
    Row(modifier.alpha(if (!enabled) 0.5f else if (pressed) 0.8f else 1f).fillMaxWidth().then(surface)
        .clickable(source, null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
        .heightIn(min = height).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (busy) Spinner()
        if (icon != null) Icon(icon, 18.dp)
        Text(text, size = if (kind == ButtonKind.ACCENT) 16.sp else 15.sp, weight = Semi, align = TextAlign.Center)
    }
}

@Composable
fun Spinner(size: Dp = 18.dp) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Canvas(Modifier.size(size).rotate(turn).semantics { contentDescription = "Working" }) {
        drawArc(Color.White, 0f, 270f, false, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Round 44 dp button filled with the accent. */
@Composable
fun RoundButton(icon: Icon, label: String, tag: String, size: Dp = 44.dp, iconSize: Dp = 21.dp, onClick: () -> Unit) =
    Box(Modifier.testTag(tag).size(size).clip(CircleShape).background(LocalAppearance.current.accentFill).border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
        .tap(onClick = onClick).semantics { contentDescription = label }, Alignment.Center) { Icon(icon, iconSize) }

@Composable
fun Avatar(name: String, size: Dp = 46.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(LocalAppearance.current.accentFill).border(1.dp, Glass.border, CircleShape).clearAndSetSemantics {}, Alignment.Center) {
        Text(CoreText.prefix(name, 1).uppercase().ifEmpty { "?" }, size = (size.value * 0.39f).sp, weight = Semi)
    }

/** Header with a round back button and a bold title, then scrolling content with 16 dp margins, at most 640 dp wide. */
@Composable
fun Page(title: String, onBack: () -> Unit, spacing: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) = Screen {
    PageColumn(spacing) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            RoundButton(Icon.BACK, "Back", "header.back", onClick = onBack)
            BasicText(title, Modifier.weight(1f).semantics { heading() }, TextStyle(color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold), maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 28.sp), overflow = TextOverflow.Ellipsis)
        }
        content()
    }
}

@Composable
fun PageColumn(spacing: Dp = 14.dp, top: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) =
    Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = top, bottom = 24.dp), Arrangement.spacedBy(spacing), content = content)
    }

/** Shown where a page has nothing to show. */
@Composable
fun Empty(title: String, icon: Icon, detail: String? = null, content: @Composable ColumnScope.() -> Unit = {}) = Screen {
    Column(Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Icon(icon, 52.dp, Color.White.copy(alpha = 0.8f))
        Text(title, size = 22.sp, weight = FontWeight.Bold, align = TextAlign.Center)
        if (detail != null) Text(detail, size = 14.sp, alpha = 0.85f, align = TextAlign.Center)
        content()
    }
}

private val fieldShape = RoundedCornerShape(14.dp)

val TextFieldState.string get() = text.toString()

@Composable
fun Field(
    state: TextFieldState, label: String, tag: String, modifier: Modifier = Modifier, prompt: String = "", size: TextUnit = 16.sp, mono: Boolean = false,
    lines: TextFieldLineLimits = TextFieldLineLimits.SingleLine, options: KeyboardOptions = KeyboardOptions.Default, onDone: (() -> Unit)? = null,
    /** Null: an ordinary field. Otherwise a password field, with its text hidden or shown. */
    hidden: Boolean? = null, trailing: (@Composable () -> Unit)? = null,
) = Row(modifier.fillMaxWidth().clip(fieldShape).background(Color.Black.copy(alpha = 0.2f)).border(1.dp, Glass.border, fieldShape).heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 10.dp),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    val style = TextStyle(color = Color.White, fontSize = size, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    val field = Modifier.weight(1f).testTag(tag).semantics { contentDescription = label }
    val action = KeyboardActionHandler { default -> onDone?.invoke() ?: default() }
    val decorator = TextFieldDecorator { inner -> Box { if (state.text.isEmpty() && prompt.isNotEmpty()) Text(prompt, size = size, mono = mono, alpha = 0.7f, maxLines = 1); inner() } }
    if (hidden == null) BasicTextField(state, field, textStyle = style, cursorBrush = SolidColor(Color.White), lineLimits = lines, keyboardOptions = options, onKeyboardAction = action, decorator = decorator)
    else BasicSecureTextField(state, field, textStyle = style, cursorBrush = SolidColor(Color.White), keyboardOptions = options, onKeyboardAction = action, decorator = decorator,
        textObfuscationMode = if (hidden) TextObfuscationMode.Hidden else TextObfuscationMode.Visible)
    trailing?.invoke()
}

/** For passphrases: never part of the state Android saves for the app when it is in the background. */
@Composable
fun rememberSecretFieldState() = remember { TextFieldState() }

/** How many passphrases are on the screen: the window is ordinary again only when the last one has gone. */
private val secured = java.util.WeakHashMap<android.view.Window, Int>()

/** While a passphrase is on screen, screenshots and the recent-apps picture are blank. */
@Composable
fun SecureWindow() {
    val window = androidx.activity.compose.LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (!com.meltemiapps.epistoli.TestHooks.isDemo) window.addFlags(flag)
        secured[window] = (secured[window] ?: 0) + 1
        onDispose { val left = (secured[window] ?: 1) - 1; if (left > 0) secured[window] = left else { secured.remove(window); window.clearFlags(flag) } }
    }
}

/** Every backup passphrase field. Keyboards must not change, suggest or learn what is typed. */
@Composable
fun PassphraseField(passphrases: Passphrase, prompt: String, state: TextFieldState, tag: String, label: String, onDone: (() -> Unit)? = null) {
    var revealed by remember { mutableStateOf(false) }
    SecureWindow()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(state, label, tag, prompt = prompt, hidden = !revealed, onDone = onDone,
            options = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Done else ImeAction.Go)) {
            Box(Modifier.testTag("$tag.reveal").clip(CircleShape).tap { revealed = !revealed }.semantics { contentDescription = if (revealed) "Hide passphrase" else "Show passphrase" }.padding(4.dp)) {
                Icon(if (revealed) Icon.EYE_OFF else Icon.EYE, 20.dp)
            }
        }
        val value = state.string
        val hint = remember(value) { unrecognizedHint(passphrases.unrecognizedWords(value)) }
        if (hint != null) Labelled(hint, Icon.INFO, Modifier.testTag("$tag.unrecognized"), size = 12.sp)
    }
}

fun unrecognizedHint(marked: List<Int>): String? = when (marked.size) {
    0 -> null
    1 -> "Word ${marked[0]} isn't in the word list. Check its spelling."
    else -> "Words ${marked.dropLast(1).joinToString(", ")} and ${marked.last()} aren't in the word list. Check their spelling."
}

@Composable
fun Labelled(text: String, icon: Icon, modifier: Modifier = Modifier, size: TextUnit = 16.sp, tint: Color = Color.White, weight: FontWeight = Semi) =
    Row(modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Icon(icon, (size.value * 1.15f).dp, tint); Text(text, size = size, weight = weight) }

@Composable
fun ErrorBanner(text: String, tag: String = "error") =
    Text(text, Modifier.testTag(tag).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(ErrorFill).padding(12.dp), size = 14.sp, weight = Semi)

/** A small explanatory card: icon and text. */
@Composable
fun Note(icon: Icon, text: String, tag: String = "note") = Card(Modifier.testTag(tag).semantics(mergeDescendants = true) {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(icon, 20.dp, Color.White.copy(alpha = 0.9f)); Text(text, size = 14.sp, alpha = 0.95f) }
}

@Composable
fun UnverifiedNote(name: String) = Note(Icon.QUESTION, "Pasted codes are Unverified: you can't be sure this code came from ${name.ifEmpty { "them" }}. Scan their code in person to verify.")

/** A solid pill with dark text, so it reads the same on every background. */
@Composable
fun VerificationBadge(verified: Boolean) =
    Row(Modifier.testTag(if (verified) "badge.verified" else "badge.unverified").semantics(mergeDescendants = true) {}.clip(CircleShape).background(if (verified) BadgeGreen else BadgeAmber).height(30.dp).padding(horizontal = 12.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Icon(if (verified) Icon.SEAL else Icon.WARNING, 16.dp, BadgeText)
        Text(if (verified) "Verified" else "Unverified", size = 13.sp, weight = FontWeight.Bold, color = BadgeText)
    }

private val bannerShape = RoundedCornerShape(14.dp)

/** Can't be dismissed: only a camera scan of their code removes it. */
@Composable
fun KeyChangeBanner(name: String) =
    Row(Modifier.testTag("banner.keychange").semantics(mergeDescendants = true) {}.fillMaxWidth().clip(bannerShape).background(Color.Black.copy(alpha = 0.32f)).border(1.dp, Warning.copy(alpha = 0.6f), bannerShape).padding(horizontal = 12.dp, vertical = 9.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        Icon(Icon.WARNING, 16.dp, Warning)
        Text("$name's key changed and hasn't been checked in person", Modifier.weight(1f, fill = false), size = 13.sp, weight = Semi)
    }

@Composable
fun KeyChangeWarning(name: String, app: String) = Card(Modifier.testTag("warning.keychange").semantics(mergeDescendants = true) {}, spacing = 8.dp) {
    Labelled("$name's key has changed", Icon.WARNING, size = 17.sp, tint = Warning)
    Text("This usually means $name has a new phone or reinstalled $app without restoring a key backup.", size = 14.sp)
    Text("Until you scan $name's code again in person, you can't be sure messages are really from $name. Next time you meet, open the QR button, tap Scan and scan their code.", size = 14.sp, alpha = 0.85f)
}

/** The full fingerprint, always: a shortened one would be easier to forge. */
@Composable
fun FingerprintView(fingerprint: Fingerprint, modifier: Modifier = Modifier, title: String? = null) {
    val groups = fingerprint.grouped.split(' ')
    Column(modifier.testTag("fingerprint").clearAndSetSemantics { contentDescription = "Fingerprint ${fingerprint.grouped}" }, Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
        if (title != null) Text(title.uppercase(), size = 11.sp, weight = Semi, spacing = 0.6.sp, alpha = 0.85f)
        Text(groups.take(5).joinToString(" "), size = 13.sp, mono = true, spacing = 0.5.sp, alpha = 0.95f)
        Text(groups.drop(5).joinToString(" "), size = 13.sp, mono = true, spacing = 0.5.sp, alpha = 0.95f)
    }
}

/** The two-option switch: a glass track with an accent-filled thumb. */
@Composable
fun <T> Segmented(selected: T, options: List<Pair<T, String>>, tag: String, onSelect: (T) -> Unit) =
    Row(Modifier.testTag(tag).fillMaxWidth().glass(22.dp).padding(4.dp).selectableGroup()) {
        for ((value, label) in options) {
            val on = value == selected
            Box(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(if (on) LocalAppearance.current.accentFill else Color.Transparent)
                .clickable(role = Role.Tab) { onSelect(value) }.semantics { this.selected = on }.heightIn(min = 40.dp).padding(horizontal = 6.dp), Alignment.Center) {
                Text(label, size = 15.sp, weight = Semi, align = TextAlign.Center)
            }
        }
    }

@Composable
fun Toggle(text: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) =
    Row(Modifier.testTag(tag).fillMaxWidth().toggleable(on, role = Role.Switch, onChange), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), size = 15.sp, weight = Semi)
        val x by animateDpAsState(if (on) 22.dp else 2.dp, label = "thumb")
        Box(Modifier.size(52.dp, 32.dp).clip(CircleShape).background(if (on) BadgeGreen else Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.offset { IntOffset(x.roundToPx(), 2.dp.roundToPx()) }.size(28.dp).clip(CircleShape).background(Color.White))
        }
    }

private fun Modifier.toggleable(value: Boolean, role: Role, onChange: (Boolean) -> Unit) = clickable(role = role) { onChange(!value) }.semantics { toggleableState = androidx.compose.ui.state.ToggleableState(value) }

@Composable
fun ValueRow(title: String, value: String, tag: String = "value") = Row(Modifier.testTag(tag).semantics(mergeDescendants = true) {}.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
    Text(title, size = 15.sp, alpha = 0.9f)
    Text(value, Modifier.weight(1f), size = 15.sp, weight = Semi, align = TextAlign.End)
}

/** One choice in a [Confirm] dialog. */
class DialogAction(val text: String, val tag: String, val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** The confirmation dialogs: dark glass, the action, then Cancel. */
@Composable
fun Confirm(title: String, message: String?, actions: List<DialogAction>, cancel: String? = "Cancel", onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit = {}) =
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.semantics { testTagsAsResourceId = true }.padding(24.dp).widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Glass.sheet).border(1.dp, Glass.border, RoundedCornerShape(28.dp))
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("dialog"), Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.fillMaxWidth().semantics { heading() }, size = 18.sp, weight = Semi, align = TextAlign.Center)
            if (message != null) Text(message, Modifier.fillMaxWidth(), size = 14.sp, alpha = 0.92f, align = TextAlign.Center)
            content()
            for (a in actions) Button(a.text, Modifier.testTag(a.tag), if (a.destructive) ButtonKind.DESTRUCTIVE else ButtonKind.ACCENT, 46.dp, enabled = a.enabled) { onDismiss(); a.onClick() }
            if (cancel != null) Button(cancel, Modifier.testTag("dialog.cancel"), ButtonKind.SOFT, onClick = onDismiss)
        }
    }

val Contact.shownFingerprint get() = Fingerprint(currentKey.fingerprint)
