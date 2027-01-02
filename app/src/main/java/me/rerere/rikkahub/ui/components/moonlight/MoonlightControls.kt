package me.rerere.rikkahub.ui.components.moonlight

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import me.rerere.rikkahub.ui.theme.MoonlightTokens

private val MoonlightWhiteFill: Color = Color(0xCCFFFFFF)
private val MoonlightDisabledInk: Color @Composable get() = MoonlightTokens.MutedInk.copy(alpha = 0.62f)

/** 主按钮（Material3 Button 参数兼容）：AccentDeep → AccentInk 渐变白字，48dp 高，禁用态不伪装可点。 */
@Composable
fun MoonlightButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerButton),
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val fill = if (enabled) {
        Modifier.background(
            Brush.verticalGradient(listOf(MoonlightTokens.AccentDeep, MoonlightTokens.AccentInk)),
            shape,
        )
    } else {
        Modifier.background(MoonlightTokens.AccentDeep.copy(alpha = MoonlightTokens.DisabledAlpha), shape)
    }
    Button(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.ButtonHeight)
            .then(fill),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = Color.White.copy(alpha = 0.78f),
        ),
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** 次按钮（原 FilledTonalButton）：半透明白 + 1dp ChipBorder + AccentInk。 */
@Composable
fun MoonlightTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerButton),
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.ButtonHeight)
            .clip(shape)
            .background(MoonlightWhiteFill, shape)
            .border(1.dp, MoonlightTokens.ChipBorder, shape),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color.Transparent,
            contentColor = MoonlightTokens.AccentInk,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = MoonlightDisabledInk,
        ),
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** 描边按钮（原 OutlinedButton）：半透明白 + 软紫边 + AccentInk。 */
@Composable
fun MoonlightOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerButton),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val outline = border ?: BorderStroke(1.dp, MoonlightTokens.ChipBorder)
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.ButtonHeight)
            .clip(shape)
            .background(Color(0x99FFFFFF), shape),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Transparent,
            contentColor = MoonlightTokens.AccentInk,
            disabledContentColor = MoonlightDisabledInk,
        ),
        border = outline,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** 文字按钮（兼容 Material3 TextButton 尾随 lambda 用法）：AccentInk、48dp 触控区、无默认紫矩形。 */
@Composable
fun MoonlightTextButtonCompat(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerButton),
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.sizeIn(
            minWidth = MoonlightTokens.TouchTargetMin,
            minHeight = MoonlightTokens.TouchTargetMin,
        ),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.textButtonColors(
            contentColor = MoonlightTokens.AccentInk,
            disabledContentColor = MoonlightDisabledInk,
        ),
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** 图标按钮（兼容 Material3 IconButton 尾随 lambda 用法）：圆形半透明白 + 软紫边，触控 ≥ 48dp。 */
@Composable
fun MoonlightIconButtonCompat(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .clip(CircleShape)
            .background(MoonlightWhiteFill, CircleShape)
            .border(1.dp, MoonlightTokens.SoftBorder, CircleShape),
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = MoonlightTokens.AccentInk,
            disabledContentColor = MoonlightDisabledInk,
        ),
        interactionSource = interactionSource,
        content = content,
    )
}

/** 原 FilledTonalIconButton 的月白版本。 */
@Composable
fun MoonlightTonalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .clip(CircleShape)
            .background(MoonlightWhiteFill, CircleShape)
            .border(1.dp, MoonlightTokens.SoftBorder, CircleShape),
        enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = Color.Transparent,
            contentColor = MoonlightTokens.AccentInk,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = MoonlightDisabledInk,
        ),
        interactionSource = interactionSource,
        content = content,
    )
}

/** 原 FilledIconButton 的月白主操作版本。 */
@Composable
fun MoonlightFilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val fill = if (enabled) {
        Modifier.background(
            Brush.verticalGradient(listOf(MoonlightTokens.AccentDeep, MoonlightTokens.AccentInk)),
            CircleShape,
        )
    } else {
        Modifier.background(MoonlightTokens.AccentDeep.copy(alpha = MoonlightTokens.DisabledAlpha), CircleShape)
    }
    FilledIconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .then(fill),
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = Color.White.copy(alpha = 0.78f),
        ),
        interactionSource = interactionSource,
        content = content,
    )
}

/** 展开式悬浮主按钮：月光紫渐变 + 16dp 圆角 + 48dp 高。 */
@Composable
fun MoonlightExtendedFAB(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerButton),
    expanded: Boolean = true,
    icon: @Composable () -> Unit = {},
    text: @Composable () -> Unit,
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.ButtonHeight)
            .background(
                Brush.verticalGradient(listOf(MoonlightTokens.AccentDeep, MoonlightTokens.AccentInk)),
                shape,
            ),
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = Color.White,
        expanded = expanded,
        icon = icon,
        text = text,
    )
}

/** 小型悬浮动作按钮：半透明白圆底 + 软紫边 + 48dp 触控区。 */
@Composable
fun MoonlightSmallFAB(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    content: @Composable () -> Unit,
) {
    SmallFloatingActionButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = MoonlightTokens.TouchTargetMin, minHeight = MoonlightTokens.TouchTargetMin)
            .clip(shape)
            .background(Color(0xE6FFFFFF), shape)
            .border(1.dp, MoonlightTokens.ChipBorder, shape),
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = MoonlightTokens.AccentInk,
        content = content,
    )
}

/** 统一 Chip：选中态淡紫底 + AccentInk 文字/描边；未选态白底 + Ink。 */
@Composable
fun MoonlightFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(50),
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.sizeIn(minHeight = MoonlightTokens.TouchTargetMin),
        enabled = enabled,
        shape = shape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MoonlightWhiteFill,
            labelColor = MoonlightTokens.Ink,
            iconColor = MoonlightTokens.Ink,
            selectedContainerColor = Color(0xFFEAE1FA),
            selectedLabelColor = MoonlightTokens.AccentInk,
            disabledContainerColor = Color(0x66FFFFFF),
            disabledLabelColor = MoonlightDisabledInk,
        ),
        border = BorderStroke(
            1.dp,
            if (selected) MoonlightTokens.Accent else MoonlightTokens.SoftBorder,
        ),
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
    )
}

/** 统一输入 Chip。 */
@Composable
fun MoonlightInputChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(50),
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    InputChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.sizeIn(minHeight = MoonlightTokens.TouchTargetMin),
        enabled = enabled,
        shape = shape,
        colors = InputChipDefaults.inputChipColors(
            containerColor = MoonlightWhiteFill,
            labelColor = MoonlightTokens.Ink,
            selectedContainerColor = Color(0xFFEAE1FA),
            selectedLabelColor = MoonlightTokens.AccentInk,
            disabledLabelColor = MoonlightDisabledInk,
        ),
        border = BorderStroke(
            1.dp,
            if (selected) MoonlightTokens.Accent else MoonlightTokens.SoftBorder,
        ),
        trailingIcon = trailingIcon,
    )
}

/** 统一分段按钮项：选中淡紫底 + AccentInk，未选白底 + Ink。 */
@Composable
fun SingleChoiceSegmentedButtonRowScope.MoonlightSegmentedButton(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerInner),
    content: @Composable () -> Unit,
) {
    SegmentedButton(
        selected = selected,
        onClick = onClick,
        modifier = modifier.sizeIn(minHeight = MoonlightTokens.TouchTargetMin),
        enabled = enabled,
        shape = shape,
        colors = SegmentedButtonDefaults.colors(
            activeContainerColor = Color(0xFFEAE1FA),
            activeContentColor = MoonlightTokens.AccentInk,
            activeBorderColor = MoonlightTokens.Accent,
            inactiveContainerColor = MoonlightWhiteFill,
            inactiveContentColor = MoonlightTokens.Ink,
            inactiveBorderColor = MoonlightTokens.SoftBorder,
            disabledActiveContainerColor = Color(0x66EAE1FA),
            disabledActiveContentColor = MoonlightDisabledInk,
            disabledInactiveContainerColor = Color(0x66FFFFFF),
            disabledInactiveContentColor = MoonlightDisabledInk,
            disabledInactiveBorderColor = MoonlightTokens.SoftBorder,
        ),
        label = content,
    )
}

/** 统一切换按钮（含连接式按钮组）：选中月光紫，未选半透明白。 */
@Composable
fun MoonlightToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    buttonSize: ToggleButtonSize = ToggleButtonSize.Medium,
    icon: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    ToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.sizeIn(minHeight = MoonlightTokens.TouchTargetMin),
        enabled = enabled,
        buttonSize = buttonSize,
        icon = icon,
        colors = ToggleButtonDefaults.colors(
            containerColor = MoonlightWhiteFill,
            contentColor = MoonlightTokens.Ink,
            checkedContainerColor = Color(0xFFEAE1FA),
            checkedContentColor = MoonlightTokens.AccentInk,
            disabledContainerColor = Color(0x66FFFFFF),
            disabledContentColor = MoonlightDisabledInk,
        ),
        content = { content() },
    )
}

/** 统一开关（对齐记忆库实值）。 */
@Composable
fun MoonlightSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = MoonlightTokens.Accent,
            checkedBorderColor = MoonlightTokens.Accent,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = MoonlightTokens.ChipBg,
            uncheckedBorderColor = MoonlightTokens.ChipBorder,
            disabledCheckedThumbColor = Color.White.copy(alpha = 0.75f),
            disabledCheckedTrackColor = MoonlightTokens.Accent.copy(alpha = MoonlightTokens.DisabledAlpha),
            disabledUncheckedThumbColor = Color.White.copy(alpha = 0.75f),
            disabledUncheckedTrackColor = MoonlightTokens.ChipBg,
            disabledUncheckedBorderColor = MoonlightTokens.SoftBorder,
        ),
    )
}

/** 统一勾选框。 */
@Composable
fun MoonlightCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = CheckboxDefaults.colors(
            checkedColor = MoonlightTokens.AccentDeep,
            uncheckedColor = MoonlightTokens.Accent,
            checkmarkColor = Color.White,
            disabledCheckedColor = MoonlightTokens.AccentDeep.copy(alpha = MoonlightTokens.DisabledAlpha),
            disabledUncheckedColor = MoonlightTokens.SoftBorder,
        ),
    )
}

/** 统一滑块：月光紫拇指与轨道。 */
@Composable
fun MoonlightSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = SliderDefaults.colors(
            thumbColor = MoonlightTokens.AccentDeep,
            activeTrackColor = MoonlightTokens.Accent,
            inactiveTrackColor = MoonlightTokens.SoftBorder,
            disabledThumbColor = MoonlightTokens.AccentDeep.copy(alpha = MoonlightTokens.DisabledAlpha),
            disabledActiveTrackColor = MoonlightTokens.SoftBorder,
            disabledInactiveTrackColor = MoonlightTokens.SoftBorder.copy(alpha = 0.5f),
        ),
    )
}

/** 统一描边输入框：白色半透明底、16dp 圆角、软紫描边、聚焦 Accent 光标。 */
@Composable
fun MoonlightOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation =
        androidx.compose.ui.text.input.VisualTransformation.None,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerInner),
    textStyle: TextStyle = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions =
        androidx.compose.foundation.text.KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        shape = shape,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = MoonlightTokens.Ink,
            unfocusedTextColor = MoonlightTokens.Ink,
            disabledTextColor = MoonlightDisabledInk,
            focusedPlaceholderColor = MoonlightTokens.MutedInk,
            unfocusedPlaceholderColor = MoonlightTokens.MutedInk,
            focusedLabelColor = MoonlightTokens.AccentInk,
            unfocusedLabelColor = MoonlightTokens.MutedInk,
            focusedBorderColor = MoonlightTokens.Accent,
            unfocusedBorderColor = MoonlightTokens.SoftBorder,
            disabledBorderColor = MoonlightTokens.SoftBorder.copy(alpha = 0.5f),
            errorBorderColor = MoonlightTokens.DangerInk,
            focusedContainerColor = MoonlightWhiteFill,
            unfocusedContainerColor = Color(0x99FFFFFF),
            disabledContainerColor = Color(0x66FFFFFF),
            errorContainerColor = MoonlightTokens.DangerContainer,
            cursorColor = MoonlightTokens.Accent,
            focusedLeadingIconColor = MoonlightTokens.AccentInk,
            unfocusedLeadingIconColor = MoonlightTokens.MutedInk,
            focusedTrailingIconColor = MoonlightTokens.AccentInk,
            unfocusedTrailingIconColor = MoonlightTokens.MutedInk,
            focusedSupportingTextColor = MoonlightTokens.MutedInk,
            unfocusedSupportingTextColor = MoonlightTokens.MutedInk,
            errorSupportingTextColor = MoonlightTokens.DangerInk,
        ),
    )
}

/** 原 Material3 字符串版 TextField 的月白版本。 */
@Composable
fun MoonlightComposeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerInner),
    textStyle: TextStyle = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        singleLine = singleLine,
        shape = shape,
        textStyle = textStyle,
        colors = TextFieldDefaults.colors(
            focusedTextColor = MoonlightTokens.Ink,
            unfocusedTextColor = MoonlightTokens.Ink,
            focusedPlaceholderColor = MoonlightTokens.MutedInk,
            unfocusedPlaceholderColor = MoonlightTokens.MutedInk,
            focusedLabelColor = MoonlightTokens.AccentInk,
            unfocusedLabelColor = MoonlightTokens.MutedInk,
            focusedContainerColor = MoonlightWhiteFill,
            unfocusedContainerColor = Color(0x99FFFFFF),
            focusedIndicatorColor = MoonlightTokens.Accent,
            unfocusedIndicatorColor = MoonlightTokens.SoftBorder,
            cursorColor = MoonlightTokens.Accent,
            focusedLeadingIconColor = MoonlightTokens.AccentInk,
            unfocusedLeadingIconColor = MoonlightTokens.MutedInk,
        ),
    )
}

/** 原 Material3 TextFieldState 版 TextField 的月白版本（保留多行高度与输入状态）。 */
@Composable
fun MoonlightStateTextField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    placeholder: (@Composable () -> Unit)? = null,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerInner),
    textStyle: TextStyle = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    TextField(
        state = state,
        modifier = modifier,
        placeholder = placeholder,
        lineLimits = lineLimits,
        shape = shape,
        textStyle = textStyle,
        leadingIcon = leadingIcon,
        colors = TextFieldDefaults.colors(
            focusedTextColor = MoonlightTokens.Ink,
            unfocusedTextColor = MoonlightTokens.Ink,
            focusedPlaceholderColor = MoonlightTokens.MutedInk,
            unfocusedPlaceholderColor = MoonlightTokens.MutedInk,
            focusedContainerColor = MoonlightWhiteFill,
            unfocusedContainerColor = Color(0x99FFFFFF),
            focusedIndicatorColor = MoonlightTokens.Accent,
            unfocusedIndicatorColor = MoonlightTokens.SoftBorder,
            cursorColor = MoonlightTokens.Accent,
            focusedLeadingIconColor = MoonlightTokens.AccentInk,
            unfocusedLeadingIconColor = MoonlightTokens.MutedInk,
        ),
    )
}

/** 统一下拉菜单面板。 */
@Composable
fun MoonlightDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerCard),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = shape,
        containerColor = Color(0xFFFCFAFE),
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        content = content,
    )
}

/** 统一确认弹窗（Material3 AlertDialog 参数兼容，保留表单/日期选择器等复杂内容）。 */
@Composable
fun MoonlightAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = RoundedCornerShape(MoonlightTokens.CornerCard),
    containerColor: Color = Color(0xFFFCFAFE),
    iconContentColor: Color = MoonlightTokens.AccentInk,
    titleContentColor: Color = MoonlightTokens.HeadInk,
    textContentColor: Color = MoonlightTokens.Ink,
    tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
    )
}

/** 统一底部弹出面板。 */
@Composable
fun MoonlightModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: androidx.compose.material3.SheetState = androidx.compose.material3.rememberModalBottomSheetState(),
    sheetGesturesEnabled: Boolean = true,
    dragHandle: @Composable () -> Unit = { BottomSheetDefaults.DragHandle(color = MoonlightTokens.SoftBorder) },
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        sheetGesturesEnabled = sheetGesturesEnabled,
        shape = RoundedCornerShape(
            topStart = MoonlightTokens.CornerGlass,
            topEnd = MoonlightTokens.CornerGlass,
        ),
        containerColor = Color(0xFFFCFAFE),
        contentColor = MoonlightTokens.Ink,
        tonalElevation = 0.dp,
        dragHandle = dragHandle,
        content = content,
    )
}

/** 统一线性进度条。 */
@Composable
fun MoonlightLinearProgressIndicator(
    progress: (() -> Float)? = null,
    modifier: Modifier = Modifier,
) {
    if (progress == null) {
        LinearProgressIndicator(
            modifier = modifier.clip(RoundedCornerShape(50)),
            color = MoonlightTokens.AccentDeep,
            trackColor = MoonlightTokens.TagBg,
        )
    } else {
        LinearProgressIndicator(
            progress = progress,
            modifier = modifier.clip(RoundedCornerShape(50)),
            color = MoonlightTokens.AccentDeep,
            trackColor = MoonlightTokens.TagBg,
        )
    }
}

/** 统一环形进度条。 */
@Composable
fun MoonlightCircularProgressIndicator(
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 4.dp,
) {
    CircularProgressIndicator(
        modifier = modifier,
        strokeWidth = strokeWidth,
        color = MoonlightTokens.AccentDeep,
        trackColor = MoonlightTokens.TagBg,
    )
}
