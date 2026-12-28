package dev.ticbox.companion.ui

import dev.ticbox.companion.api.PairingFailure
import dev.ticbox.companion.api.PairingFailureKind
import dev.ticbox.companion.api.TransferCause
import dev.ticbox.companion.api.TransferStage
import dev.ticbox.companion.ui.pairing.TransferReport
import dev.ticbox.companion.ui.pairing.problemForTransfer
import dev.ticbox.companion.ui.pairing.transferProblem
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class TransferReportTest {
    @Test
    fun noFreeFormDataIsIncluded() {
        val raw = "id=12345678 private@example.org 11:22:33:44:55:66 Bearer hidden\nfile=/tmp/data"
        val problem = PairingFailure(PairingFailureKind.LINK, raw).problemForTransfer()
        assertEquals(
            "TicBox transfer report v1\napp=unknown\nandroid_api=35\ncode=T07-00\nstage=CONNECT\ncause=UNKNOWN\nassociation_observed=true\nbond_confirmed=false\n",
            TransferReport(problem, associationObserved = true, bonded = false).render(raw, 35),
        )
        assertTrue("app=1.0.22-beta.1" in TransferReport(problem).render("1.0.22-beta.1", 35))
    }

    @Test
    fun stableDistinctCodesForEachStep() {
        assertEquals(
            TransferStage.entries.size,
            TransferStage.entries.map { it.code }.distinct().size,
        )
        assertEquals(
            TransferCause.entries.size,
            TransferCause.entries.map { it.code }.distinct().size,
        )
        val failures = PhoneVerification.Failure.entries.map { it.transferProblem() }
        assertEquals(failures.size, failures.map { it.code }.distinct().size)
        for (failure in failures) {
            assertTrue(failure.code.matches(Regex("T[0-9]{2}-[0-9]{2}")))
            assertFalse("bond" in TransferReport(failure).render(null, 35))
        }
    }
}
