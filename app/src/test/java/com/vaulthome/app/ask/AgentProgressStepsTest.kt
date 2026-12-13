package com.vaulthome.app.ask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live agent steps from strands-agent progress: detail/text rendering (PR #6 workers) and the old name-only lines. */
class AgentProgressStepsTest {
    private val job = AgentJob("vh-agent-1", "towerx-coding-agent", "towerx", "gripwalk was installed", null, 0L)
    private var seq = 0L

    private fun p(state: String, tool: String? = null, detail: String? = null, toolStatus: String? = null, text: String? = null,
                  turn: Int? = null, reason: String? = null, changed: List<String> = emptyList()) =
        AgentProgress(job.id, "towerx-coding-agent", ++seq, state, tool = tool, toolStatus = toolStatus, turn = turn,
            reason = reason, detail = detail, text = text, changedFiles = changed)

    private fun run(vararg ps: AgentProgress): AgentJob = ps.fold(job) { j, x -> AgentJobs.applyProgress(j, x, 1L) }

    @Test fun parsesTheNewOptionalFields() {
        val p = AgentProgress.parse("""{"@type":"AgentProgress","id":"a","seq":3,"state":"ToolCall","tool":"read","detail":"Inventory/Ski boots.md"}""")!!
        assertEquals("Inventory/Ski boots.md", p.detail)
        assertEquals("Reading Ski boots.md", p.stepLine())
        val t = AgentProgress.parse("""{"@type":"AgentProgress","id":"a","seq":4,"state":"Text","text":"Found it."}""")!!
        assertEquals("💬 Found it.", t.stepLine())
        val d = AgentProgress.parse("""{"@type":"AgentProgress","id":"a","seq":9,"state":"Done","answer":"ok","changedFiles":["Inventory/Ski boots.md","Notes/Sports inventory.md"]}""")!!
        assertEquals(listOf("Inventory/Ski boots.md", "Notes/Sports inventory.md"), d.changedFiles)
        assertEquals("Done · changed Ski boots.md, Sports inventory.md", d.stepLine())
        val old = AgentProgress.parse("""{"@type":"AgentProgress","id":"a","seq":5,"state":"ToolCall","tool":"read"}""")!!
        assertEquals(null, old.detail)
        assertEquals("→ read", old.stepLine())
    }

    @Test fun describesEachToolKind() {
        assertEquals("Searching “gripwalk”", AgentProgress.describeTool("vault_search", "gripwalk"))
        assertEquals("Editing Sports inventory.md", AgentProgress.describeTool("edit", "Inventory/Sports inventory.md"))
        assertEquals("Writing a.txt", AgentProgress.describeTool("write", "a.txt"))
        assertEquals("Using skill vault-edit", AgentProgress.describeTool("skills", "vault-edit"))
        assertEquals("Running ls -la", AgentProgress.describeTool("shell", "ls -la"))
    }

    @Test fun detailedWorkerShowsReadableStepsAndCollapsesRepeats() {
        val j = run(
            p("Accepted"), p("Running"), p("Turn", turn = 1),
            p("ToolCall", "skills", "vault-edit"), p("ToolResult", "skills", toolStatus = "success"),
            p("Turn", turn = 2), p("Text", text = "Looking for the GripWalk notes."),
            p("ToolCall", "vault_search", "gripwalk"), p("ToolResult", "vault_search", toolStatus = "success"),
            p("ToolCall", "read", "Inventory/Ski boots.md"), p("ToolResult", "read", toolStatus = "success"),
            p("ToolCall", "read", "Inventory/Ski boots.md"), p("ToolResult", "read", toolStatus = "success"),
            p("ToolCall", "read", "Inventory/Ski boots.md"), p("ToolResult", "read", toolStatus = "success"),
            p("ToolCall", "edit", "Inventory/Sports inventory.md"), p("ToolResult", "edit", toolStatus = "error"),
            p("Blocked", reason = "turn limit reached after editing: Inventory/Ski boots.md"),
        )
        assertEquals(
            listOf(
                "Accepted", "Running",
                "Using skill vault-edit",
                "💬 Looking for the GripWalk notes.",
                "Searching “gripwalk”",
                "Reading Ski boots.md ×3",
                "Editing Sports inventory.md",
                "✗ edit failed (error)",
                "Stopped: turn limit reached after editing: Inventory/Ski boots.md",
            ),
            j.steps,
        )
        assertTrue(j.detailedSteps)
        assertEquals("turn limit reached after editing: Inventory/Ski boots.md", j.reason)
        assertEquals(AgentJob.Phase.Failed, j.phase)
    }

    @Test fun errorReasonIsShownAsSent() {
        val j = run(p("Running"), p("Error", reason = "agent run failed: context window full after editing: a.md"))
        assertEquals("Error: agent run failed: context window full after editing: a.md", j.steps.last())
        assertEquals("agent run failed: context window full after editing: a.md", j.reason)
    }

    @Test fun olderWorkersKeepTheNameOnlyLines() {
        val j = run(
            p("Running"), p("Turn", turn = 1), p("ToolCall", "read"), p("ToolResult", "read", toolStatus = "success"),
            p("Turn", turn = 2), p("ToolCall", "read"), p("ToolResult", "read", toolStatus = "success"), p("Blocked"),
        )
        assertEquals(
            listOf("Running", "Turn 1", "→ read", "✓ read", "Turn 2", "→ read", "✓ read", "Stopped: turn limit reached"),
            j.steps,
        )
        assertEquals("turn limit reached", j.reason)
    }

    @Test fun collapseCountsUpAndStopsAtADifferentLine() {
        var s = listOf<String>()
        repeat(10) { s = AgentJobs.appendCollapsed(s, "Reading Ski boots.md") }
        s = AgentJobs.appendCollapsed(s, "Reading Skiing.md")
        assertEquals(listOf("Reading Ski boots.md ×10", "Reading Skiing.md"), s)
    }
}
