package com.alwayside.android

import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    @Test fun zoomedAndPannedImageSelectionUsesItsCurrentTransform() {
        val display=Bounds(-300f,-100f,900f,500f)
        assertEquals(PixelCrop(600,300,600,300),Geometry.crop(Bounds(0f,50f,300f,200f),display,2400,1200))
        assertEquals(PixelCrop(600,300,600,300),Geometry.crop(Bounds(300f,200f,0f,50f),display,2400,1200))
        assertNull(Geometry.crop(Bounds(950f,0f,990f,100f),display,2400,1200))
    }
    @Test fun letterboxAndReversedDragMapToSamePixels() {
        val display = Geometry.fit(1000,2000,600,800)
        assertEquals(Bounds(100f,0f,500f,800f),display)
        assertEquals(PixelCrop(250,500,500,1000), Geometry.crop(Bounds(400f,600f,200f,200f), display,1000,2000))
    }
    @Test fun oversizeAndTinySelectionCannotEscapeImage() {
        val display = Geometry.fit(2000,1000,600,800)
        assertEquals(PixelCrop(0,0,2000,1000),Geometry.crop(Bounds(-10f,-10f,800f,900f),display,2000,1000))
        assertNull(Geometry.crop(Bounds(3f,300f,5f,302f),display,2000,1000))
        assertNull(Geometry.crop(Bounds(10f,10f,20f,20f),display,2000,1000))
    }

    @Test fun newDragKeepsOldPreviewUntilItCanFormASelection() {
        val drag = CropDrag(100f, 100f, touchSlop = 16)
        drag.moveTo(110f, 110f)
        assertNull(drag.preview)
        assertNull(drag.selectionAt(110f, 110f))
        drag.moveTo(140f, 104f)
        assertNull(drag.preview)
        drag.moveTo(70f, 80f)
        assertEquals(Bounds(100f, 100f, 70f, 80f), drag.preview)

        drag.moveTo(100f, 80f)
        assertEquals(Bounds(100f, 100f, 100f, 80f), drag.preview)
        assertNull(drag.selectionAt(100f, 80f))
        assertEquals(Bounds(100f, 100f, 135f, 80f), drag.selectionAt(135f, 80f))
    }

    @Test fun cropConfirmationFitsInsideEachReleaseCornerOfLargeSelection() {
        val selected = Bounds(30f, 100f, 270f, 350f)
        assertEquals(CropButtonPosition(214, 294), cropButton(selected, right = true, bottom = true))
        assertEquals(CropButtonPosition(38, 294), cropButton(selected, right = false, bottom = true))
        assertEquals(CropButtonPosition(214, 108), cropButton(selected, right = true, bottom = false))
        assertEquals(CropButtonPosition(38, 108), cropButton(selected, right = false, bottom = false))
    }

    @Test fun smallSelectionPutsConfirmationAboveOrBelowTheReleaseCorner() {
        val selected = Bounds(30f, 100f, 130f, 200f)
        assertEquals(CropButtonPosition(106, 208), cropButton(selected, right = true, bottom = true))
        assertEquals(CropButtonPosition(6, 208), cropButton(selected, right = false, bottom = true))
        assertEquals(CropButtonPosition(106, 44), cropButton(selected, right = true, bottom = false))
        assertEquals(CropButtonPosition(6, 44), cropButton(selected, right = false, bottom = false))
    }

    @Test fun insideConfirmationRequiresBothRoomAndNoMoreThanFifteenPercentCoverage() {
        assertEquals(CropButtonPosition(154, 140), cropButton(Bounds(50f, 100f, 210f, 196f)))
        assertEquals(CropButtonPosition(186, 203), cropButton(Bounds(50f, 100f, 210f, 195f)))
        assertEquals(CropButtonPosition(252, 168), cropButton(Bounds(0f, 100f, 300f, 160f)))
    }

    @Test fun confirmationUsesFixedFallbackOrderWithinTheSafeArea() {
        assertEquals(CropButtonPosition(0, 208), cropButton(Bounds(2f, 100f, 80f, 200f), right = false))
        assertEquals(CropButtonPosition(252, 344), cropButton(Bounds(250f, 400f, 299f, 480f)))
        assertEquals(CropButtonPosition(163, 432), cropButton(Bounds(115f, 0f, 155f, 480f)))
        assertEquals(CropButtonPosition(48, 432), cropButton(Bounds(0f, 0f, 40f, 480f), right = false))
        assertEquals(CropButtonPosition(252, 0),
            Geometry.cropButtonPosition(Bounds(0f, 0f, 300f, 60f), true, true, 300, 100, 48, 8))
    }

    private fun cropButton(selection: Bounds, right: Boolean = true, bottom: Boolean = true) =
        Geometry.cropButtonPosition(selection, right, bottom, 300, 480, 48, 8)
}
