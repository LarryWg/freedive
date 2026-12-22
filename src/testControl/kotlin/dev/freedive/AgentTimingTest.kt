package dev.freedive

import dev.freedive.AgentTiming.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentTimingTest {
    private var now = 1_000L
    private val timing = AgentTiming { now }

    private fun at(ms: Long, mark: Mark) {
        now = 1_000L + ms
        timing.mark(mark)
    }

    @Test fun reportsEachTurnRelativeToRunStartAndSumsCompleteSpans() {
        timing.mark(Mark.PREVIEW)
        now = 1_010L
        timing.turn(model = true)
        at(400, Mark.TEXT)
        at(520, Mark.REPLY)
        at(540, Mark.PREVIEW)
        at(900, Mark.APPROVED)
        at(1_000, Mark.DISPATCH)
        at(1_030, Mark.CHANGED)
        at(1_050, Mark.CHANGED)
        at(1_300, Mark.ACCEPTED)
        timing.turn(model = false)
        at(1_310, Mark.PREVIEW)
        at(1_400, Mark.DISPATCH)
        timing.retried()
        now = 1_000L + 1_500
        timing.reason = "agent_unverified"
        assertEquals(
            "{\"end\":\"failed\",\"reason\":\"agent_unverified\",\"ms\":1500,\"turns\":2,\"calls\":1,\"retries\":1," +
                "\"sent\":[10,-1],\"text\":[400,-1],\"reply\":[520,-1],\"preview\":[540,1310]," +
                "\"approved\":[900,-1],\"dispatch\":[1000,1400],\"changed\":[1030,-1],\"accepted\":[1300,-1]," +
                "\"spent\":{\"model\":510,\"prepare\":20,\"review\":360,\"act\":100,\"settle\":300}}",
            timing.end("failed")
        )
        assertNull(timing.end("stopped"))
    }

    @Test fun ignoresUnknownTimesAndReportsAnEmptyRun() {
        timing.turn(model = true)
        timing.mark(Mark.TEXT, -1)
        now = 1_200L
        assertEquals(
            "{\"end\":\"stopped\",\"ms\":200,\"turns\":1,\"calls\":1,\"retries\":0,\"sent\":[0],\"text\":[-1]," +
                "\"reply\":[-1],\"preview\":[-1],\"approved\":[-1],\"dispatch\":[-1],\"changed\":[-1],\"accepted\":[-1]," +
                "\"spent\":{\"model\":0,\"prepare\":0,\"review\":0,\"act\":0,\"settle\":0}}",
            timing.end("stopped")
        )
    }
}
