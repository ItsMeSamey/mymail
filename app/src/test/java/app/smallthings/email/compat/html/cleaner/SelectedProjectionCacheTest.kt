package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.smallthingz.blitz.EmailHtmlView.LayoutWire

class SelectedProjectionCacheTest {
    private val source = "<html>" + "real local sanitized data ".repeat(850) + "</html>"
    private val display = HtmlDisplayPolicy("<meta name=reader>", null, listOf("mail"))
    private val style = ReaderHtmlCache.ProjectionStyle(false, false, -1, 0xff252525.toInt(), 7, 9, "--reader", "canvas")
    private val value = ReaderHtmlCache.ProjectionResult(source + "<!-- completed -->", true)
    private fun owner(cache: ReaderHtmlCache) = ReaderHtmlCache.ProjectionOwner(
        cache.currentProjectionEpoch(), "account-A", 1L, 2L, "uid", 3L, 100, true,
    )
    private fun store(cache: ReaderHtmlCache, owner: ReaderHtmlCache.ProjectionOwner, canonical: String = source,
        policy: HtmlDisplayPolicy = display, generated: Boolean = false): String {
        val valid = requireNotNull(cache.messageAtGeneration(cache.currentGeneration(), owner.account, owner.folder, owner.id, owner.uid))
        return cache.render(valid, canonical, policy, generated) { canonical }
    }
    @Test fun requiresTheSameAuthoritativeSanitizerEntryAndOwnerWithNoCrossPolicyOrSourceEffects() {
        val cache = ReaderHtmlCache()
        val key = owner(cache)
        val canonical = store(cache,key)
        cache.rememberSelectedResult(key,style,canonical,value)
        assertThat(cache.selectedResult(key,style,canonical)).isSameInstanceAs(value)
        assertThat(requireNotNull(cache.selectedResult(key,style,canonical)).tableRowSpan).isTrue()
        assertThat(cache.selectedProjectionBytes >= 2L * value.html.length).isTrue()
        val clone = String(canonical.toCharArray())
        assertThat(clone).isEqualTo(canonical)
        assertThat(cache.selectedResult(key,style,clone)).isNull()
        assertThat(cache.selectedResult(key,style,canonical.dropLast(1) + "!")).isNull()
        for (wrong in listOf(key.copy(account="other"),key.copy(folder=8),key.copy(id=3),key.copy(uid="other"),
                key.copy(rootPart=6),key.copy(zoom=170),key.copy(fit=false),key.copy(epoch=key.epoch+1))) {
            assertThat(cache.selectedResult(wrong,style,canonical)).isNull()
        }
        for (other in listOf(style.copy(dark=true),style.copy(original=true),style.copy(background=2),style.copy(ink=4),
                style.copy(muted=5),style.copy(link=17),style.copy(canvas="other"),style.copy(quote="--other"))) {
            assertThat(cache.selectedResult(key,other,canonical)).isNull()
        }
        val other = owner(cache).copy(uid="next",id=4,rootPart=8)
        val next = store(cache,other,String(source.toCharArray()))
        cache.rememberSelectedResult(other,style,next,ReaderHtmlCache.ProjectionResult(next,false))
        assertThat(cache.selectedResult(key,style,source)).isNull()
        assertThat(cache.selectedResult(other,style,next)).isNotNull()
        cache.forgetSelectedProjection(other)
        assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
    }
    @Test fun trimAccountAndReplacedDatabaseRejectOldWorkersEvenIfIdentifiersAndBytesAreReused() {
        for (retire in listOf<(ReaderHtmlCache) -> Unit>({ it.clear() },{ it.removeAccount("account-A") },
                { it.invalidateSelectedProjection() })) {
            val cache = ReaderHtmlCache()
            val old = owner(cache)
            store(cache,old)
            cache.rememberSelectedResult(old,style,source,value)
            retire(cache)
            assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
            val current=owner(cache)
            assertThat(current.epoch).isNotEqualTo(old.epoch)
            store(cache,current)
            cache.rememberSelectedResult(old,style,source,value)
            assertThat(cache.selectedResult(old,style,source)).isNull()
            assertThat(cache.selectedResult(current,style,source)).isNull()
            cache.rememberSelectedResult(current,style,source,value)
            assertThat(cache.selectedResult(current,style,source)).isSameInstanceAs(value)
        }
    }
    @Test fun retiredPendingSlotCannotReplaceTheCurrentWireOrDropTheProjectedHtml() {
        val cache = ReaderHtmlCache()
        val owner = owner(cache)
        val canonical = store(cache, owner)
        cache.rememberSelectedResult(owner, style, canonical, value)
        val publicBytes = cache.selectedProjectionBytes
        val epoch = cache.currentWireEpoch()
        val wire = mock<LayoutWire>()
        whenever(wire.retainedBytes()).thenReturn(73_890L)
        val stale = requireNotNull(cache.beginWire(epoch, owner, canonical))
        val current = requireNotNull(cache.beginWire(epoch, owner, canonical))
        cache.stageWire(current, wire)
        assertThat(cache.selectedProjectionBytes).isEqualTo(publicBytes + 73_890L)
        cache.stageWire(stale, wire)
        assertThat(cache.takeWire(stale)).isNull()
        assertThat(cache.takeWire(current)).isSameInstanceAs(wire)
        cache.rememberSelectedWire(epoch, owner, style, canonical, value, wire)
        assertThat(cache.selectedWire(epoch, owner, style, canonical, value)).isSameInstanceAs(wire)

        val other = mock<LayoutWire>()
        whenever(other.retainedBytes()).thenReturn(73_890L)
        val wider = requireNotNull(cache.beginWire(epoch, owner, canonical))
        cache.stageWire(wider, other)
        assertThat(cache.takeWire(wider)).isNull()
        assertThat(cache.selectedWire(epoch, owner, style, canonical, value)).isSameInstanceAs(wire)
        assertThat(cache.selectedProjectionBytes).isEqualTo(publicBytes + 73_890L)

        cache.retireSelectedWire()
        cache.rememberSelectedWire(epoch, owner, style, canonical, value, wire)
        assertThat(cache.selectedWire(epoch, owner, style, canonical, value)).isNull()
        assertThat(cache.selectedProjectionBytes).isEqualTo(publicBytes)
        assertThat(cache.selectedResult(owner, style, canonical)).isSameInstanceAs(value)
    }

    @Test fun onlyTheSamePreviouslyCommittedWindowedResultMayReopenItsDiskLayout() {
        val cache = ReaderHtmlCache()
        val owner = owner(cache)
        val canonical = store(cache, owner)
        cache.rememberSelectedResult(owner, style, canonical, value)
        val epoch = cache.currentWireEpoch()
        assertThat(cache.hadCommittedWire(epoch, owner, style, canonical, value)).isEqualTo(false)
        val wire = mock<LayoutWire>()
        whenever(wire.retainedBytes()).thenReturn(73_890L)
        cache.rememberSelectedWire(epoch, owner, style, canonical, value, wire)
        cache.retireSelectedWire()
        val next = cache.currentWireEpoch()
        assertThat(cache.selectedWire(next, owner, style, canonical, value)).isNull()
        assertThat(cache.hadCommittedWire(next, owner, style, canonical, value)).isTrue()
        assertThat(cache.hadCommittedWire(epoch, owner, style, canonical, value)).isEqualTo(false)
        assertThat(cache.hadCommittedWire(next, owner.copy(folder=2), style, canonical, value)).isEqualTo(false)
        assertThat(cache.hadCommittedWire(next, owner, style.copy(dark=true), canonical, value)).isEqualTo(false)
        assertThat(cache.hadCommittedWire(next, owner, style, String(canonical.toCharArray()), value)).isEqualTo(false)
        assertThat(cache.hadCommittedWire(next, owner, style, canonical, value.copy())).isEqualTo(false)
        cache.invalidateSelectedProjection()
        assertThat(cache.hadCommittedWire(next, owner, style, canonical, value)).isEqualTo(false)
    }

    @Test fun sanitizerPolicySizeGenerationAndBudgetEvictionLeaveNoRetainedDerivative() {
        val cache = ReaderHtmlCache(maxEntries=1)
        val key = owner(cache)
        store(cache,key)
        cache.rememberSelectedResult(key,style,source,value)
        store(cache,key.copy(id=20),"unused")
        assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
        store(cache,key)
        cache.rememberSelectedResult(key,style,source,value)
        store(cache,key,source,display.copy(classes=listOf("different-policy")))
        assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
        cache.rememberSelectedResult(key,style,source,value)
        assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
        val current=owner(cache)
        val generated=String(source.toCharArray())
        store(cache,current,generated,display.copy(classes=listOf("different-policy")),true)
        cache.rememberSelectedResult(current,style,generated,value)
        assertThat(cache.selectedProjectionBytes).isEqualTo(0L)
        val budget = ReaderHtmlCache(maxBytes = source.length*2+1500)
        val bounded=owner(budget)
        store(budget,bounded)
        budget.rememberSelectedResult(bounded,style,source,value)
        assertThat(budget.selectedProjectionBytes).isEqualTo(0L)
        val dark = ReaderHtmlCache()
        val darkOwner = owner(dark)
        store(dark,darkOwner)
        val darkStyle = style.copy(dark=true,background=0xff101215.toInt(),canvas="dark")
        val darkResult = ReaderHtmlCache.ProjectionResult("x".repeat(308859), false)
        dark.rememberSelectedResult(darkOwner,darkStyle,source,darkResult)
        assertThat(dark.selectedResult(darkOwner,darkStyle,source)).isSameInstanceAs(darkResult)
        assertThat(dark.selectedProjectionBytes in (2L*308859)..(672L*1024)).isTrue()
        val ordinary = ReaderHtmlCache()
        val ok=owner(ordinary)
        store(ordinary,ok)
        ordinary.rememberSelectedResult(ok,style,source,ReaderHtmlCache.ProjectionResult("a".repeat(320*1024+1),false))
        assertThat(ordinary.selectedProjectionBytes).isEqualTo(0L)
    }
}
