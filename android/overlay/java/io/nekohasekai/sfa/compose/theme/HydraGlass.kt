package io.nekohasekai.sfa.compose.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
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

internal val GlassPanelShape = RoundedCornerShape(22.dp)
internal val GlassDialogShape = RoundedCornerShape(28.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun hydraBarColors() = TopAppBarDefaults.topAppBarColors(
    containerColor = HydraSidebar.copy(alpha = .92f),
    scrolledContainerColor = HydraRaised.copy(alpha = .96f),
    titleContentColor = HydraText,
    actionIconContentColor = HydraCyan,
)

// Paint the light field behind the scrolling surfaces once per viewport size.
internal fun Modifier.hydraBackdrop(): Modifier = drawWithCache {
    val radius = size.minDimension.coerceAtLeast(1f)
    val cyan = Brush.radialGradient(listOf(HydraCyan.copy(alpha = .17f), Color.Transparent),
        center = Offset(size.width * .04f, size.height * .18f), radius = radius * .85f)
    val violet = Brush.radialGradient(listOf(HydraViolet.copy(alpha = .19f), Color.Transparent),
        center = Offset(size.width * 1.04f, size.height * .58f), radius = radius * .86f)
    onDrawBehind {
        drawRect(HydraBg)
        drawRect(cyan)
        drawRect(violet)
    }
}

private val panelFill = Brush.linearGradient(
    0f to HydraRaised.copy(alpha = .74f), .45f to HydraPanel.copy(alpha = .59f),
    1f to HydraRaised.copy(alpha = .76f),
)
private val panelRim = Brush.linearGradient(
    0f to HydraText.copy(alpha = .48f), .19f to HydraCyan.copy(alpha = .33f),
    .48f to HydraBorder.copy(alpha = .65f), .75f to HydraViolet.copy(alpha = .30f),
    1f to HydraText.copy(alpha = .25f),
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

// A curved highlight and the two reflected edges keep the power control distinct in both states.
internal fun Modifier.hydraPowerLens(active: Boolean): Modifier = clip(CircleShape).drawWithCache {
    val radius = size.minDimension.coerceAtLeast(1f)
    val lens = Brush.linearGradient(
        0f to HydraRaised, .5f to HydraPanel, 1f to HydraSidebar,
        start = Offset.Zero, end = Offset(size.width * .7f, size.height),
    )
    val light = Brush.radialGradient(
        listOf(HydraCyan.copy(alpha = if (active) .42f else .24f), Color.Transparent),
        center = Offset(size.width * .22f, -size.height * .20f), radius = radius * .95f,
    )
    val reflection = Brush.radialGradient(
        listOf(HydraViolet.copy(alpha = if (active) .44f else .26f), Color.Transparent),
        center = Offset(size.width * .94f, size.height * 1.15f), radius = radius * .83f,
    )
    onDrawBehind {
        drawRect(lens)
        drawRect(light)
        drawRect(reflection)
    }
}.border(2.dp, panelRim, CircleShape)
