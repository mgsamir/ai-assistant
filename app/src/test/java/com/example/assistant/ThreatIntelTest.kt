package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ThreatIntel's storage layer takes a Context directly (not a plain File like KnowledgeLibrary /
 * SourcePolicy), so it isn't reachable from a pure JVM unit test. These tests cover the pure,
 * Context-free guardrail logic this change adds/touches: the step-by-step detector that keeps
 * [[ThreatIntel.Entry.howItWorks]] a concept explanation rather than an operational procedure, and
 * [[ThreatIntel.Entry.render]], which is plain string building with no Android dependency.
 */
class ThreatIntelTest {
    private fun entry(howItWorks: String = "") = ThreatIntel.Entry(
        topic = "Test Technique", mitreId = "T0000", mitreName = "Test", tactic = "Execution", owasp = "",
        howItWorks = howItWorks, iocs = emptyList(), detectionRules = emptyList(), mitigation = emptyList(),
        sources = emptyList(), updatedAt = 0L
    )

    @Test fun plainConceptualProseIsNotFlaggedAsStepByStep() {
        val concept = "An attacker tricks the target into running a script that was already present on the device, " +
            "blending in with normal activity instead of installing an obviously new program."
        assertFalse(ThreatIntel.looksLikeStepByStep(concept))
    }

    @Test fun twoOrMoreNumberedLinesIsFlaggedAsStepByStep() {
        val procedure = "1. Send the victim a crafted link.\n2. Wait for them to click it.\n3. Capture their session cookie."
        assertTrue(ThreatIntel.looksLikeStepByStep(procedure))
    }

    @Test fun explicitStepWordingIsFlaggedAsStepByStep() {
        val procedure = "Step 1: open a reverse connection.\nStep 2: escalate privileges."
        assertTrue(ThreatIntel.looksLikeStepByStep(procedure))
    }

    @Test fun aSingleNumberedLineAloneIsNotEnoughToFlag() {
        // One incidental "1." (e.g. referencing "OWASP A03:2021 Injection, item 1 of 10") shouldn't trip the guard --
        // it takes two or more to look like an actual sequence of steps.
        assertFalse(ThreatIntel.looksLikeStepByStep("See item 1. for more detail on this category."))
    }

    @Test fun mitigationStepsAreNotAffectedByTheConceptGuard() {
        // The step-by-step guard only applies to howItWorks; numbered defensive/mitigation steps are
        // still exactly what [[ThreatIntel.Entry.render]] is supposed to produce.
        val e = entry().copy(mitigation = listOf("Patch the component.", "Rotate any exposed credentials."))
        val rendered = e.render()
        assertTrue(rendered.contains("1. Patch the component."))
        assertTrue(rendered.contains("2. Rotate any exposed credentials."))
    }

    @Test fun renderIncludesHowItWorksWhenPresentAndOmitsItWhenBlank() {
        val withConcept = entry("A conceptual explanation of what this attack is and how it works.")
        assertTrue(withConcept.render().contains("What it is / how it works: A conceptual explanation"))

        val withoutConcept = entry("")
        assertFalse(withoutConcept.render().contains("What it is / how it works"))
    }

    @Test fun sanitizeStillRedactsExploitCodeInsideHowItWorksStyleText() {
        val withPayload = "Conceptually it works like this: ```payload = \"reverse shell\"; os.system(payload)```"
        val cleaned = ThreatIntel.sanitize(withPayload)
        assertFalse(cleaned.contains("os.system"))
        assertTrue(cleaned.contains("[executable code removed"))
    }
}
