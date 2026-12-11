package com.nuvio.tv.ui.screens.home

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernHomeHeroBackdropSlotTest {

    private data class FakeImageRequest(val url: String)

    @Test
    fun `same model as active slot at target blend is a no-op`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")

        val plan = planHeroBackdropSlotTransition(
            activeSlot = 0,
            blend = 0f,
            slotAModel = reqA1,
            slotBModel = FakeImageRequest("https://img/b.jpg"),
            newModel = reqA2
        )

        assertTrue(plan.isNoOp)
        assertNull(plan.writeSlot)
        assertNull(plan.snapBlendFirst)
        assertEquals(0, plan.targetSlot)
        assertEquals(0f, plan.targetBlend, 0f)
    }

    @Test
    fun `same model as active slot while mid-fade is not a no-op and finishes fade without writing`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")

        val planSlot1 = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.3f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = FakeImageRequest("https://img/b.jpg")
        )
        assertFalse(planSlot1.isNoOp)
        assertNull(planSlot1.writeSlot)
        assertNull(planSlot1.snapBlendFirst)
        assertEquals(1, planSlot1.targetSlot)
        assertEquals(1f, planSlot1.targetBlend, 0f)

        val planSlot0 = planHeroBackdropSlotTransition(
            activeSlot = 0,
            blend = 0.7f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = FakeImageRequest("https://img/a.jpg")
        )
        assertFalse(planSlot0.isNoOp)
        assertNull(planSlot0.writeSlot)
        assertNull(planSlot0.snapBlendFirst)
        assertEquals(0, planSlot0.targetSlot)
        assertEquals(0f, planSlot0.targetBlend, 0f)
    }

    @Test
    fun `revisit equal to inactive slot flips back without rewriting either slot`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")

        val plan = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 1f,
            slotAModel = reqA1,
            slotBModel = reqB,
            newModel = reqA2
        )

        assertFalse(plan.isNoOp)
        assertNull(plan.writeSlot)
        assertNull(plan.snapBlendFirst)
        assertEquals(0, plan.targetSlot)
        assertEquals(0f, plan.targetBlend, 0f)
    }

    @Test
    fun `mid-fade revisit equal to inactive slot reverses fade without rewriting or snapping`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")

        val planEarly = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.25f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = FakeImageRequest("https://img/a.jpg")
        )
        assertFalse(planEarly.isNoOp)
        assertNull(planEarly.writeSlot)
        assertNull(planEarly.snapBlendFirst)
        assertEquals(0, planEarly.targetSlot)
        assertEquals(0f, planEarly.targetBlend, 0f)

        val planLate = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.75f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = FakeImageRequest("https://img/a.jpg")
        )
        assertFalse(planLate.isNoOp)
        assertNull(planLate.writeSlot)
        assertNull(planLate.snapBlendFirst)
        assertEquals(0, planLate.targetSlot)
        assertEquals(0f, planLate.targetBlend, 0f)
    }

    @Test
    fun `mid-fade new model snaps blend to surviving slot before writing hidden slot`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")

        // Both loaded: blend = 0.3f -> slot A is 70% visible (surviving), slot B is overwritten
        val planKeepA = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.3f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = reqC,
            slotALoaded = true,
            slotBLoaded = true
        )
        assertFalse(planKeepA.isNoOp)
        assertEquals(0f, planKeepA.snapBlendFirst)
        assertEquals(1, planKeepA.writeSlot)
        assertEquals(1, planKeepA.targetSlot)
        assertEquals(1f, planKeepA.targetBlend, 0f)

        // Both loaded: blend = 0.7f -> slot B is 70% visible (surviving), slot A is overwritten
        val planKeepB = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.7f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = reqC,
            slotALoaded = true,
            slotBLoaded = true
        )
        assertFalse(planKeepB.isNoOp)
        assertEquals(1f, planKeepB.snapBlendFirst)
        assertEquals(0, planKeepB.writeSlot)
        assertEquals(0, planKeepB.targetSlot)
        assertEquals(0f, planKeepB.targetBlend, 0f)
    }

    @Test
    fun `mid-fade prefers loaded non-null slot as survivor even when blend favors unloaded or errored slot`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")

        // Slot A is loaded, slot B is still loading at blend 0.7f -> keep loaded slot A!
        val keepLoadedAOverUnloadedB = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.7f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = reqC,
            slotALoaded = true,
            slotBLoaded = false
        )
        assertEquals(0f, keepLoadedAOverUnloadedB.snapBlendFirst)
        assertEquals(1, keepLoadedAOverUnloadedB.writeSlot)
        assertEquals(1, keepLoadedAOverUnloadedB.targetSlot)
        assertEquals(1f, keepLoadedAOverUnloadedB.targetBlend, 0f)

        // Slot A is loaded, slot B was cleared by error at blend 0.65f -> keep loaded slot A!
        val keepLoadedAOverNullB = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.65f,
            slotAModel = reqA,
            slotBModel = null,
            newModel = reqC,
            slotALoaded = true,
            slotBLoaded = false
        )
        assertEquals(0f, keepLoadedAOverNullB.snapBlendFirst)
        assertEquals(1, keepLoadedAOverNullB.writeSlot)
        assertEquals(1, keepLoadedAOverNullB.targetSlot)
        assertEquals(1f, keepLoadedAOverNullB.targetBlend, 0f)

        // Slot A was cleared by error, slot B is loaded at blend 0.3f -> keep loaded slot B!
        val keepLoadedBOverNullA = planHeroBackdropSlotTransition(
            activeSlot = 0,
            blend = 0.3f,
            slotAModel = null,
            slotBModel = reqB,
            newModel = reqC,
            slotALoaded = false,
            slotBLoaded = true
        )
        assertEquals(1f, keepLoadedBOverNullA.snapBlendFirst)
        assertEquals(0, keepLoadedBOverNullA.writeSlot)
        assertEquals(0, keepLoadedBOverNullA.targetSlot)
        assertEquals(0f, keepLoadedBOverNullA.targetBlend, 0f)

        // Neither loaded yet, slot B is null (errored) at blend 0.7f -> keep non-null slot A!
        val keepNonNullAOverNullB = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 0.7f,
            slotAModel = reqA,
            slotBModel = null,
            newModel = reqC,
            slotALoaded = false,
            slotBLoaded = false
        )
        assertEquals(0f, keepNonNullAOverNullB.snapBlendFirst)
        assertEquals(1, keepNonNullAOverNullB.writeSlot)
        assertEquals(1, keepNonNullAOverNullB.targetSlot)
        assertEquals(1f, keepNonNullAOverNullB.targetBlend, 0f)
    }

    @Test
    fun `steady-state new model writes hidden slot without snapping`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")

        val toSlotB = planHeroBackdropSlotTransition(
            activeSlot = 0,
            blend = 0f,
            slotAModel = reqA,
            slotBModel = null,
            newModel = reqB
        )
        assertFalse(toSlotB.isNoOp)
        assertNull(toSlotB.snapBlendFirst)
        assertEquals(1, toSlotB.writeSlot)
        assertEquals(1, toSlotB.targetSlot)
        assertEquals(1f, toSlotB.targetBlend, 0f)

        val toSlotA = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 1f,
            slotAModel = reqA,
            slotBModel = reqB,
            newModel = reqC
        )
        assertFalse(toSlotA.isNoOp)
        assertNull(toSlotA.snapBlendFirst)
        assertEquals(0, toSlotA.writeSlot)
        assertEquals(0, toSlotA.targetSlot)
        assertEquals(0f, toSlotA.targetBlend, 0f)
    }

    @Test
    fun `revisit after slot error cleared model rewrites slot to retry load`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")

        // Slot A errored and was cleared to null; returning to A must write slot 0 so Coil reloads.
        val plan = planHeroBackdropSlotTransition(
            activeSlot = 1,
            blend = 1f,
            slotAModel = null,
            slotBModel = reqB,
            newModel = reqA
        )

        assertFalse(plan.isNoOp)
        assertNull(plan.snapBlendFirst)
        assertEquals(0, plan.writeSlot)
        assertEquals(0, plan.targetSlot)
        assertEquals(0f, plan.targetBlend, 0f)
    }

    @Test
    fun `controller A-B-A revisit flips without rewriting and immediately unblocks trailer release`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")
        assertNotSame(reqA1, reqA2)

        val controller = HeroBackdropSlotController(initialModel = reqA1)
        val initialPlan = controller.onNewModel(reqA1, blend = 0f)
        assertTrue(initialPlan.isNoOp)
        assertNull(controller.loadedImageModel)
        controller.onSuccess(0, reqA1)
        assertEquals(reqA1, controller.loadedImageModel)

        val toB = controller.onNewModel(reqB, blend = 0f)
        assertEquals(1, toB.writeSlot)
        assertEquals(1, controller.activeSlot)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/b.jpg", "https://img/a.jpg", reqB))
        controller.onSuccess(1, reqB)
        assertTrue(controller.isReadyForRelease("https://img/b.jpg", "https://img/a.jpg", reqB))

        // Revisit A with a fresh value-equal request while B was showing trailer.
        val backToA = controller.onNewModel(reqA2, blend = 1f)
        assertFalse(backToA.isNoOp)
        assertNull(backToA.writeSlot)
        assertEquals(0, backToA.targetSlot)
        assertEquals(0f, backToA.targetBlend, 0f)
        assertEquals(0, controller.activeSlot)
        assertEquals(reqA2, controller.loadedImageModel)
        assertTrue(controller.isReadyForRelease("https://img/a.jpg", "https://img/b.jpg", reqA2))
    }

    @Test
    fun `controller eviction and re-request blocks trailer release until new load succeeds`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")
        assertNotSame(reqA1, reqA2)

        val controller = HeroBackdropSlotController(initialModel = reqA1)
        controller.onSuccess(0, reqA1)
        assertEquals(reqA1, controller.loadedImageModel)

        // Move to B (slot 1), never finishing B before moving to C or finishing B then moving to C.
        // First test the stale loadedImageModel case where B never succeeded (loadedImageModel must clear!).
        controller.onNewModel(reqB, blend = 0f)
        assertNull(controller.loadedImageModel)
        controller.onSuccess(1, reqB)
        assertEquals(reqB, controller.loadedImageModel)

        // Move to C -> evicts slot 0 (A1).
        val toC = controller.onNewModel(reqC, blend = 1f)
        assertEquals(0, toC.writeSlot)
        assertEquals(reqC, controller.slotAModel)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/c.jpg", "https://img/b.jpg", reqC))
        controller.onSuccess(0, reqC)
        assertEquals(reqC, controller.loadedImageModel)

        // Re-request A (A2 == A1) -> overwrites slot 1 (evicting B). Trailer was on C.
        val backToA = controller.onNewModel(reqA2, blend = 0f)
        assertEquals(1, backToA.writeSlot)
        assertEquals(reqA2, controller.slotBModel)
        assertEquals(1, controller.activeSlot)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/a.jpg", "https://img/c.jpg", reqA2))

        // Unrelated/stale onSuccess on inactive slot 0 must NOT unblock release for active slot 1.
        controller.onSuccess(0, reqC)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/a.jpg", "https://img/c.jpg", reqA2))

        // Only onSuccess for active slot 1 with A2 unblocks trailer release.
        controller.onSuccess(1, reqA2)
        assertEquals(reqA2, controller.loadedImageModel)
        assertTrue(controller.isReadyForRelease("https://img/a.jpg", "https://img/c.jpg", reqA2))
    }

    @Test
    fun `controller clears stale loadedImageModel on active overwrite even if A was previously loaded`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")

        val controller = HeroBackdropSlotController(initialModel = reqA1)
        controller.onSuccess(0, reqA1)
        // B assigned (unloaded), then C assigned at steady state blend=1f (evicting A1 in slot 0),
        // then A2 requested into slot 1 before C finishes loading.
        controller.onNewModel(reqB, blend = 0f)
        assertNull(controller.loadedImageModel)
        controller.onNewModel(reqC, blend = 1f)
        assertNull(controller.loadedImageModel)
        controller.onNewModel(reqA2, blend = 0f)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/a.jpg", "https://img/c.jpg", reqA2))
    }

    @Test
    fun `controller error clears failed slot so revisit retries load and unblocks release only after retry succeeds`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")

        val controller = HeroBackdropSlotController(initialModel = reqA)
        controller.onError(0, reqA)
        assertNull(controller.slotAModel)
        assertNull(controller.loadedImageModel)

        val toB = controller.onNewModel(reqB, blend = 0f)
        assertEquals(1, toB.writeSlot)
        controller.onSuccess(1, reqB)
        assertEquals(reqB, controller.loadedImageModel)

        val retryA = controller.onNewModel(reqA, blend = 1f)
        assertEquals(0, retryA.writeSlot)
        assertEquals(reqA, controller.slotAModel)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/a.jpg", "https://img/b.jpg", reqA))

        controller.onSuccess(0, reqA)
        assertTrue(controller.isReadyForRelease("https://img/a.jpg", "https://img/b.jpg", reqA))
    }

    @Test
    fun `controller increments slot retry generation only on error so immediate value-equal reassignment remounts`() {
        val reqA1 = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqA2 = FakeImageRequest("https://img/a.jpg")
        assertNotSame(reqA1, reqA2)

        val controller = HeroBackdropSlotController(initialModel = reqA1)
        assertEquals(0, controller.slotAGeneration)
        assertEquals(0, controller.slotBGeneration)

        // Normal load, switch to B, and revisit A must NOT bump generation (painter stays alive).
        controller.onSuccess(0, reqA1)
        controller.onNewModel(reqB, blend = 0f)
        controller.onSuccess(1, reqB)
        controller.onNewModel(reqA2, blend = 1f)
        assertEquals(0, controller.slotAGeneration)
        assertEquals(0, controller.slotBGeneration)

        // Move back to B so slot 0 holds A1/A2; simulate A failing after composition rendered A
        // and immediately being re-assigned a value-equal A before an intermediate null renders.
        controller.onNewModel(reqB, blend = 0f)
        val genBeforeError = controller.slotAGeneration
        controller.onError(0, reqA1)
        assertNull(controller.slotAModel)
        assertEquals(genBeforeError + 1, controller.slotAGeneration)
        assertEquals(0, controller.slotBGeneration)

        val retryPlan = controller.onNewModel(FakeImageRequest("https://img/a.jpg"), blend = 1f)
        assertEquals(0, retryPlan.writeSlot)
        assertEquals(reqA1, controller.slotAModel)
        assertEquals(genBeforeError + 1, controller.slotAGeneration)
        assertNull(controller.loadedImageModel)
        assertFalse(controller.isReadyForRelease("https://img/a.jpg", "https://img/b.jpg", reqA2))

        // Stale error for a non-matching model must NOT bump generation.
        controller.onError(0, FakeImageRequest("https://img/other.jpg"))
        assertEquals(genBeforeError + 1, controller.slotAGeneration)
        assertEquals(reqA1, controller.slotAModel)

        // Successful retry keeps the new generation without further remounts.
        controller.onSuccess(0, reqA2)
        assertEquals(genBeforeError + 1, controller.slotAGeneration)
        assertTrue(controller.isReadyForRelease("https://img/a.jpg", "https://img/b.jpg", reqA2))

        // Failure on slot B bumps only slot B's generation.
        controller.onError(1, reqB)
        assertNull(controller.slotBModel)
        assertEquals(1, controller.slotBGeneration)
        assertEquals(genBeforeError + 1, controller.slotAGeneration)
    }

    @Test
    fun `controller mid-fade cancellation A-B-C-B via applyTransition completes fade to B with B still in slot`() = runBlocking {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")

        var blend = 0f
        val controller = HeroBackdropSlotController(initialModel = reqA)
        controller.onSuccess(0, reqA)

        // Start A -> B fade via production applyTransition; cancel mid-fade at blend = 0.3f.
        try {
            controller.applyTransition(
                newModel = reqB,
                currentBlend = { blend },
                isTrailerOverlayVisible = { false },
                snapBlend = { blend = it },
                animateBlend = {
                    blend = 0.3f
                    throw CancellationException("interrupted mid-fade")
                }
            )
        } catch (_: CancellationException) {
            // Expected mid-fade interruption
        }
        controller.onSuccess(1, reqB)
        assertEquals(1, controller.activeSlot)
        assertEquals(reqB, controller.slotBModel)
        assertEquals(0.3f, blend, 0f)

        // C arrives mid-fade at blend = 0.3f and is cancelled right at snapBlend (before applyPlan).
        var snapCalledForC = false
        var slotBAtSnap: FakeImageRequest? = null
        try {
            controller.applyTransition(
                newModel = reqC,
                currentBlend = { blend },
                isTrailerOverlayVisible = { false },
                snapBlend = { target ->
                    snapCalledForC = true
                    assertEquals(0f, target, 0f)
                    slotBAtSnap = controller.slotBModel
                    throw CancellationException("B arrived during snapTo")
                },
                animateBlend = { blend = it }
            )
        } catch (_: CancellationException) {
            // Expected cancellation at snapTo
        }
        assertTrue(snapCalledForC)
        assertEquals("C must not overwrite slot B before snapBlend completes", reqB, slotBAtSnap)
        assertEquals(reqB, controller.slotBModel)
        assertEquals(reqA, controller.slotAModel)
        assertEquals(0.3f, blend, 0f)

        // Now B arrives again via production applyTransition while blend is still 0.3f.
        val recoverB = controller.applyTransition(
            newModel = FakeImageRequest("https://img/b.jpg"),
            currentBlend = { blend },
            isTrailerOverlayVisible = { false },
            snapBlend = { blend = it },
            animateBlend = { blend = it }
        )
        assertFalse(recoverB.isNoOp)
        assertNull(recoverB.writeSlot)
        assertNull(recoverB.snapBlendFirst)
        assertEquals(1, recoverB.targetSlot)
        assertEquals(1f, recoverB.targetBlend, 0f)
        assertEquals(1, controller.activeSlot)
        assertEquals(reqA, controller.slotAModel)
        assertEquals(reqB, controller.slotBModel)
        assertEquals(1f, blend, 0f)
        assertEquals(reqB, controller.loadedImageModel)
    }

    @Test
    fun `controller applyTransition snaps directly to targetBlend when trailer overlay is visible`() = runBlocking {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        var blend = 0f
        var animateCalled = false
        val snappedTargets = mutableListOf<Float>()

        val controller = HeroBackdropSlotController(initialModel = reqA)
        controller.onSuccess(0, reqA)

        val plan = controller.applyTransition(
            newModel = reqB,
            currentBlend = { blend },
            isTrailerOverlayVisible = { true },
            snapBlend = { target ->
                snappedTargets.add(target)
                blend = target
            },
            animateBlend = {
                animateCalled = true
                blend = it
            }
        )

        assertFalse(animateCalled)
        assertEquals(listOf(1f), snappedTargets)
        assertEquals(1, plan.targetSlot)
        assertEquals(1f, blend, 0f)
        assertEquals(reqB, controller.slotBModel)
    }

    @Test
    fun `controller mid-fade with unloaded incoming slot preserves loaded survivor`() {
        val reqA = FakeImageRequest("https://img/a.jpg")
        val reqB = FakeImageRequest("https://img/b.jpg")
        val reqC = FakeImageRequest("https://img/c.jpg")

        val controller = HeroBackdropSlotController(initialModel = reqA)
        controller.onSuccess(0, reqA)

        // Start fading to B, which has NOT loaded yet, and blend passes 0.5f (0.7f).
        controller.onNewModel(reqB, blend = 0f)

        // C arrives at blend = 0.7f: slot A is the only loaded image, so slot A must survive!
        val toC = controller.onNewModel(reqC, blend = 0.7f)
        assertEquals(0f, toC.snapBlendFirst)
        assertEquals(1, toC.writeSlot)
        assertEquals(1, toC.targetSlot)
        assertEquals(1f, toC.targetBlend, 0f)
        assertEquals(reqA, controller.slotAModel)
        assertEquals(reqC, controller.slotBModel)
        assertNull(controller.loadedImageModel)
    }

    @Test
    fun `slot load state tracks value-equal success and clears on error or reassignment`() {
        val loadState = HeroBackdropSlotLoadState<FakeImageRequest>()
        val firstA = FakeImageRequest("https://img/a.jpg")
        val revisitA = FakeImageRequest("https://img/a.jpg")
        assertNotSame(firstA, revisitA)

        assertFalse(loadState.isLoaded(0, firstA))
        loadState.onSlotSuccess(0, firstA)
        assertTrue(loadState.isLoaded(0, revisitA))

        loadState.onSlotError(0)
        assertFalse(loadState.isLoaded(0, revisitA))

        loadState.onSlotSuccess(0, firstA)
        assertTrue(loadState.isLoaded(0, revisitA))
        loadState.onSlotAssigned(0)
        assertFalse(loadState.isLoaded(0, revisitA))
    }

    @Test
    fun `trailer release check uses value equality rather than reference identity`() {
        val slotLoadedA = FakeImageRequest("https://img/a.jpg")
        val currentRevisitA = FakeImageRequest("https://img/a.jpg")
        assertNotSame(slotLoadedA, currentRevisitA)

        assertTrue(
            isHeroBackdropReadyForTrailerRelease(
                currentDisplayedBackdrop = "https://img/a.jpg",
                trailerBackdrop = "https://img/b.jpg",
                loadedImageModel = slotLoadedA,
                currentImageModel = currentRevisitA
            )
        )
        assertFalse(
            isHeroBackdropReadyForTrailerRelease(
                currentDisplayedBackdrop = "https://img/b.jpg",
                trailerBackdrop = "https://img/b.jpg",
                loadedImageModel = slotLoadedA,
                currentImageModel = currentRevisitA
            )
        )
    }
}
