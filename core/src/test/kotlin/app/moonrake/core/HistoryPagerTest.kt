package app.moonrake.core

import app.moonrake.core.files.HistoryPager
import app.moonrake.core.files.HistoryState
import app.moonrake.core.files.JobResult
import app.moonrake.core.session.Outcome
import app.moonrake.mock.MockFile
import app.moonrake.mock.MockJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPagerTest {
    private fun Rig.pager(): HistoryPager = HistoryPager(session, scope).also { p -> scope.launch { p.follow() } }

    private suspend fun HistoryPager.wait(what: String, test: (HistoryState) -> Boolean): HistoryState =
        withTimeoutOrNull(5_000) { state.first(test) } ?: throw AssertionError("Timed out waiting for $what. Last: ${state.value.copy(jobs = emptyList())}, ${state.value.jobs.size} jobs")

    private fun Rig.past(count: Int) = repeat(count) { printer.history += MockJob("%06d".format(40 - it), "old_$it.gcode", "completed", 1_790_000_000.0 - it, 1.0, 600.0, 660.0, 900.0) }

    @Test fun `the first page comes with totals`() = Rig().run {
        val s = pager().wait("the first page") { it.loaded }
        assertEquals(listOf("cable_clip.gcode", "bracket_v4.gcode", "fan_duct.gcode", "spool_holder.gcode", "deleted_part.gcode"), s.jobs.map { it.file })
        assertEquals(listOf(JobResult.Completed, JobResult.Cancelled, JobResult.Completed, JobResult.Interrupted, JobResult.Completed), s.jobs.map { it.result })
        assertFalse("its file is gone", s.jobs.last().exists)
        assertFalse("all of them fit on one page", s.more)
        assertEquals(81, s.totals!!.jobs)
    }

    @Test fun `older prints come page by page until there are none left`() = Rig().run {
        past(60)
        val p = pager()
        assertEquals(30, p.wait("the first page") { it.loaded }.jobs.size)
        repeat(3) { p.more() } // A fast fling asks more than once.
        assertEquals(60, p.wait("the second page") { it.jobs.size > 30 }.jobs.size)
        p.more()
        val all = p.wait("the last page") { !it.more }
        assertEquals(65, all.jobs.map { it.id }.toSet().size)
        assertEquals(65, all.jobs.size)
        p.more()
        delay(200)
        assertEquals("30, 30 and 5, each asked for once", 3, mock.called("server.history.list"))
    }

    @Test fun `a new print shows up without losing the pages already loaded`() = Rig(pace = 5.0).run {
        past(60)
        val p = pager()
        p.wait("the first page") { it.loaded }
        p.more()
        p.wait("the second page") { it.jobs.size == 60 }
        printer.printing("bracket_v4.gcode", 0.3)
        val s = p.wait("the new print") { it.jobs.first().result == JobResult.InProgress }
        assertEquals("as many as before, so the last one waits on the next page", 60, s.jobs.map { it.id }.toSet().size)
        assertTrue(s.more)
        p.more()
        assertEquals(66, p.wait("the rest") { !it.more }.jobs.map { it.id }.toSet().size)
        printer.finishNow()
        assertEquals("cable_clip.gcode", p.wait("its end") { it.jobs.first().result == JobResult.Completed && it.jobs.first().file == "bracket_v4.gcode" }.jobs[1].file)
    }

    @Test fun `a print cannot be repeated once its file is deleted`() = Rig().run {
        past(60)
        printer.files += MockFile("old_50.gcode")
        val p = pager()
        fun HistoryState.offers(file: String) = jobs.first { it.file == file }.exists
        assertTrue(p.wait("the list") { it.loaded }.offers("fan_duct.gcode"))
        p.more()
        assertTrue(p.wait("the second page") { it.jobs.size == 60 }.offers("old_50.gcode"))
        live()
        assertEquals(Outcome.Done, controls.deleteFile("fan_duct.gcode"))
        p.wait("the change") { !it.offers("fan_duct.gcode") }
        assertEquals(Outcome.Done, controls.deleteFile("old_50.gcode"))
        assertEquals("also far down", 60, p.wait("the change on the second page") { !it.offers("old_50.gcode") }.jobs.size)
    }

    @Test fun `a Moonraker without history explains itself`() = Rig().run {
        mock.missing = setOf("server.history.list")
        val s = pager().wait("the explanation") { it.error != null }
        assertTrue(s.error!!, "[history]" in s.error)
        assertFalse(s.loaded)
    }

    @Test fun `an empty history is not an error`() = Rig().run {
        printer.history.clear()
        val s = pager().wait("the answer") { it.loaded }
        assertTrue(s.jobs.isEmpty() && s.error == null && !s.more)
    }
}
