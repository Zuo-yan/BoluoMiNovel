package com.novelai.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.novelai.assistant.ui.components.GlassBackdropPolicy
import com.novelai.assistant.ui.components.resolveComposeHazeState
import com.novelai.assistant.ui.components.shouldApplyComposeDropShadow
import com.novelai.assistant.ui.components.shouldUseNativeHonorGlass
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassBackdropPolicyTest {
    @Test fun onlyAutomaticGlassCanUseTheNativeBackdrop() {
        assertTrue(shouldUseNativeHonorGlass(true, false, GlassBackdropPolicy.AUTO))
        assertFalse(shouldUseNativeHonorGlass(false, false, GlassBackdropPolicy.AUTO))
        assertFalse(shouldUseNativeHonorGlass(true, true, GlassBackdropPolicy.AUTO))
        assertFalse(shouldUseNativeHonorGlass(true, false, GlassBackdropPolicy.AUTO, preferStatic = true))
        assertFalse(shouldUseNativeHonorGlass(true, false, GlassBackdropPolicy.COMPOSE_STATIC))
        assertFalse(shouldUseNativeHonorGlass(true, false, GlassBackdropPolicy.COMPOSE_LIVE_BLUR))
    }

    @Test fun scrollContentDisablesSamplingWhileDraggableOverlayKeepsIt() {
        val haze = HazeState()
        assertNull(resolveComposeHazeState(haze, GlassBackdropPolicy.COMPOSE_STATIC))
        assertSame(haze, resolveComposeHazeState(haze, GlassBackdropPolicy.COMPOSE_LIVE_BLUR, preferStatic = true))
        assertSame(haze, resolveComposeHazeState(haze, GlassBackdropPolicy.AUTO))
        assertNull(resolveComposeHazeState(haze, GlassBackdropPolicy.AUTO, preferStatic = true))
        assertNull(resolveComposeHazeState(null, GlassBackdropPolicy.COMPOSE_LIVE_BLUR))
    }

    @Test fun translucentComposeGlassSkipsDropShadowToAvoidWhiteBlockArtifact() {
        val haze = HazeState()
        assertFalse(shouldApplyComposeDropShadow(true, 6.dp, null, Color.Red.copy(alpha = 0.14f)))
        assertFalse(shouldApplyComposeDropShadow(true, 6.dp, haze, null))
        assertFalse(shouldApplyComposeDropShadow(false, 6.dp, null, null))
        assertFalse(shouldApplyComposeDropShadow(true, 0.dp, null, null))
        assertTrue(shouldApplyComposeDropShadow(true, 6.dp, null, null))
        assertTrue(shouldApplyComposeDropShadow(true, 6.dp, null, Color.White.copy(alpha = 0.92f)))
    }
}
