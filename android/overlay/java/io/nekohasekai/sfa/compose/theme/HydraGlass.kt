package io.nekohasekai.sfa.compose.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

internal val GlassPanelShape = RoundedCornerShape(18.dp)
internal val GlassDialogShape = RoundedCornerShape(20.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun hydraBarColors() = TopAppBarDefaults.topAppBarColors(
    containerColor = HydraBg,
    scrolledContainerColor = HydraRaised.copy(alpha = .96f),
    titleContentColor = HydraText,
    actionIconContentColor = HydraMuted,
)

// Paint the light field behind the scrolling surfaces once per viewport size.
internal fun Modifier.hydraBackdrop(): Modifier = drawWithCache {
    val radius = size.minDimension.coerceAtLeast(1f)
    val cyan = Brush.radialGradient(listOf(HydraCyan.copy(alpha = .055f), Color.Transparent),
        center = Offset(size.width * .04f, size.height * .18f), radius = radius * .85f)
    val violet = Brush.radialGradient(listOf(HydraViolet.copy(alpha = .09f), Color.Transparent),
        center = Offset(size.width * 1.04f, size.height * .58f), radius = radius * .86f)
    onDrawBehind {
        drawRect(HydraBg)
        drawRect(cyan)
        drawRect(violet)
    }
}

private val panelFill = Brush.linearGradient(
    0f to HydraRaised.copy(alpha = .94f), 1f to HydraPanel.copy(alpha = .90f),
)
private val panelRim = Brush.linearGradient(
    0f to HydraText.copy(alpha = .19f), .45f to HydraBorder, 1f to HydraViolet.copy(alpha = .15f),
)

internal fun Modifier.hydraGlass(shape: Shape = GlassPanelShape): Modifier =
    clip(shape).background(panelFill).border(1.dp, panelRim, shape)

@Composable
internal fun HydraGlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.hydraGlass(),
        shape = GlassPanelShape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent, contentColor = HydraText),
        content = content,
    )
}
