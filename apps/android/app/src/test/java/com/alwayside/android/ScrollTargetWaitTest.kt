package com.alwayside.android

import com.alwayside.android.ScrollTargetWait.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class ScrollTargetWaitTest {
    private val article = ScrollTarget("reader", 7)

    @Test fun closingMenuCanTemporarilyHideEvenAnAlreadySeenWindow() {
        val wait = ScrollTargetWait(null, 0)
        assertEquals(Result.WAIT, wait.observe(null, 270))
        assertEquals(Result.WAIT, wait.observe(article, 390))
        assertEquals(Result.WAIT, wait.observe(null, 510))
        assertEquals(Result.WAIT, wait.observe(article, 630))
        assertEquals(Result.READY, wait.observe(article, 750))
    }

    @Test fun afterConsentWaitsForTheOriginalAppEvenIfItsWindowWasRecreated() {
        val wait = ScrollTargetWait(article.owner, 0)
        val permission = ScrollTarget("permission", 20)
        assertEquals(Result.WAIT, wait.observe(permission, 300))
        assertEquals(Result.WAIT, wait.observe(permission, 900))
        assertEquals(Result.WAIT, wait.observe(article, 1200))
        val recreated = article.copy(windowId = 8)
        assertEquals(Result.WAIT, wait.observe(recreated, 1320))
        assertEquals(Result.READY, wait.observe(recreated, 1440))
    }

    @Test fun identifiesAnActualAppSwitchSeparatelyFromAnUnreadableWindow() {
        val wait = ScrollTargetWait(article.owner, 0)
        val other = ScrollTarget("another-app", 4)
        assertEquals(Result.WAIT, wait.observe(other, 400))
        assertEquals(Result.OTHER_APP, wait.observe(other, 2600))
        assertEquals(Result.UNAVAILABLE, ScrollTargetWait(article.owner, 0).observe(null, 2600))
    }
}
