package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RexModelsTest {
    @Test
    fun parsesView() {
        val json = org.json.JSONObject(
            """
            {"revision":3,"session_id":"session:abc","label":"work","active_window_id":"window:w",
             "windows":[{"window_id":"window:w","label":"shell","focused_block_id":"block:b","layers":[
               {"blocks":[{"block_id":"block:b","label":"shell","creator_name":"com.superlogical.terminal"}]}
             ]}]}
            """.trimIndent(),
        )
        val view = parseView(json)
        assertEquals("work", view.label)
        assertEquals("block:b", view.focusedBlock()?.id)
        assertEquals(1, view.windows.size)
    }

    /**
     * The pane bar lists the panes flat; the hint that says where the shown pane sits needs the shapes
     * Rex laid them out in, which only the layout tree carries.
     */
    @Test
    fun readsWhereEachPaneSitsFromTheLayoutTree() {
        val json = org.json.JSONObject(
            """
            {"revision":1,"session_id":"session:s","label":"work","active_window_id":"window:w",
             "windows":[{"window_id":"window:w","label":"shell","focused_block_id":"b2","layers":[
               {"bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split":{"direction":"horizontal","ratio":0.5,
                 "before":{"rect":[0,0,0.5,1],"block_id":"b1"},
                 "after":{"rect":[0.5,0,0.5,1],"split":{"direction":"vertical","ratio":0.5,
                   "before":{"rect":[0.5,0,0.5,0.5],"block_id":"b2"},
                   "after":{"rect":[0.5,0.5,0.5,0.5],"block_id":"b3"}}}}},
                "blocks":[{"block_id":"b1"},{"block_id":"b2"},{"block_id":"b3"}]}
             ]}]}
            """.trimIndent(),
        )
        val window = parseView(json).windows.single()
        assertEquals(listOf("b1", "b2", "b3"), window.blocks.map { it.id })
        assertEquals(
            listOf(
                "b1" to listOf(0f, 0f, 0.5f, 1f),
                "b2" to listOf(0.5f, 0f, 0.5f, 0.5f),
                "b3" to listOf(0.5f, 0.5f, 0.5f, 0.5f),
            ),
            window.placements.map { it.blockId to listOf(it.x, it.y, it.width, it.height) },
        )
        val root = requireNotNull(window.splitLayout())
        assertEquals(SplitDirection.Horizontal, root.direction)
        assertEquals(0.5f, root.ratio, 0.001f)
        assertEquals("b1", root.beforeBlockId)
        assertEquals("b2", root.afterBlockId)
        val nested = root.after as LayoutNode.Split
        assertEquals(SplitDirection.Vertical, nested.direction)
        assertEquals("b2", nested.beforeBlockId)
        assertEquals("b3", nested.afterBlockId)
        assertEquals("b1|b2|Horizontal", root.id)
        assertEquals("b2|b3|Vertical", nested.id)
    }

    @Test
    fun nestedSameDirectionSplitsPickAdjacentDividerBlocks() {
        val json = org.json.JSONObject(
            """
            {"revision":1,"session_id":"session:s","label":"work","active_window_id":"window:w",
             "windows":[{"window_id":"window:w","label":"shell","focused_block_id":"b1","layers":[
               {"bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split":{"direction":"horizontal","ratio":0.66,
                 "before":{"rect":[0,0,0.66,1],"split":{"direction":"horizontal","ratio":0.5,
                   "before":{"rect":[0,0,0.33,1],"block_id":"b1"},
                   "after":{"rect":[0.33,0,0.33,1],"block_id":"b2"}}},
                 "after":{"rect":[0.66,0,0.34,1],"block_id":"b3"}}},
                "blocks":[{"block_id":"b1"},{"block_id":"b2"},{"block_id":"b3"}]}
             ]}]}
            """.trimIndent(),
        )
        val root = requireNotNull(parseView(json).windows.single().splitLayout())
        // Outer horizontal divider separates b2 (rightmost of before) and b3 (after).
        assertEquals("b2", root.beforeBlockId)
        assertEquals("b3", root.afterBlockId)
        val inner = root.before as LayoutNode.Split
        assertEquals("b1", inner.beforeBlockId)
        assertEquals("b2", inner.afterBlockId)
    }

    @Test
    fun shownPaneIsTheActiveTabsFocusedPane() {
        val view = view(
            active = "w2",
            window("w1", focused = "a", "a", "b"),
            window("w2", focused = "d", "c", "d", "e"),
        )
        assertEquals("d", view.focusedBlock()?.id)
        assertEquals("w2", view.activeWindow()?.id)
    }

    @Test
    fun reopeningASessionPrefersThePaneLastShownOnThePhone() {
        val view = view(
            active = "w1",
            window("w1", focused = "a", "a", "b"),
            window("w2", focused = "c", "c", "d"),
        )
        assertEquals("d", view.paneToShow(remembered = "d")?.id)
        // Gone, or never seen: fall back to the pane Rex has focused, where the desktop is.
        assertEquals("a", view.paneToShow(remembered = "gone")?.id)
        assertEquals("a", view.paneToShow(remembered = null)?.id)
    }

    /** Opening a tab from the home shows that tab: its remembered pane if it has it, else its own focus. */
    @Test
    fun openingATabShowsAPaneOfThatTab() {
        val view = view(
            active = "w1",
            window("w1", focused = "a", "a", "b"),
            window("w2", focused = "c", "c", "d"),
        )
        assertEquals("d", view.paneToShow(remembered = "d", windowId = "w2")?.id)
        // The remembered pane is in another tab: the asked-for tab wins, on the pane it has focused.
        assertEquals("c", view.paneToShow(remembered = "b", windowId = "w2")?.id)
        assertEquals("c", view.paneToShow(remembered = null, windowId = "w2")?.id)
        // A tab that is gone falls back to the session's own choice.
        assertEquals("b", view.paneToShow(remembered = "b", windowId = "gone")?.id)
    }

    /** Rex reports a program's status as one record at a time; a cleared record goes away. */
    @Test
    fun aStatusEventReplacesOrClearsItsRecord() {
        val working = org.json.JSONObject(
            """{"id":"","record":{"state":"working","updated_at":"2026-12-26T11:19:00Z"},"reason":"report"}""",
        )
        val records = applyStatusEvent(emptyMap(), working)
        val workingSummary = summarizeStatus(records.values.toList())
        assertEquals("working", workingSummary?.state)
        assertEquals(1798283940000L, workingSummary?.updatedAtMs)
        val idle = org.json.JSONObject(
            """{"id":"","record":{"state":"idle","updated_at":"2026-12-26T19:24:00+08:00"},"reason":"report"}""",
        )
        val idleSummary = summarizeStatus(applyStatusEvent(records, idle).values.toList())
        assertEquals("idle", idleSummary?.state)
        assertEquals(1798284240000L, idleSummary?.updatedAtMs)
        val cleared = org.json.JSONObject("""{"id":"","record":null,"reason":"clear"}""")
        assertNull(summarizeStatus(applyStatusEvent(records, cleared).values.toList()))
    }

    @Test
    fun summarizeStatusPrefersNewestRecordWithinSameState() {
        val untimestamped = ProgramRecord("u", "done", null, "codex", "no-ts", updatedAtMs = null)
        val older = ProgramRecord("a", "done", null, "codex", "old", updatedAtMs = 1_000L)
        val newer = ProgramRecord("b", "done", null, "codex", "new", updatedAtMs = 5_000L)
        assertEquals("b", summarizeStatus(listOf(older, newer))?.id)
        assertEquals("a", summarizeStatus(listOf(untimestamped, older))?.id)
        assertEquals("b", summarizeStatus(listOf(untimestamped, older, newer))?.id)
        assertNull(parseRfc3339Millis("not-a-timestamp"))
    }

    /** The phone shows its own pane: that pane's tab is active and the pane focused, whatever Rex has. */
    @Test
    fun aViewIsShownOnThePhonesOwnPlace() {
        val view = view(
            active = "w1",
            window("w1", focused = "a", "a", "b"),
            window("w2", focused = "c", "c", "d"),
        )
        val placed = view.placedAt("d")
        assertEquals("w2", placed.activeWindowId)
        assertEquals("d", placed.focusedBlock()?.id)
        // The other tab keeps the pane it had.
        assertEquals("a", placed.windows[0].focusedBlockId)
        // A pane that is gone, or no place yet, leaves Rex's choice as it is.
        assertEquals(view, view.placedAt("gone"))
        assertEquals(view, view.placedAt(null))
        // When already placed at the target pane, returns the exact same instance without copying.
        org.junit.Assert.assertSame(view, view.placedAt("a"))
        org.junit.Assert.assertSame(placed, placed.placedAt("d"))

        // withOwner returns the exact same instance when unchanged, and only copies the affected window.
        val owned = view.withOwner("d", "client:1")
        org.junit.Assert.assertSame(view.windows[0], owned.windows[0])
        assertEquals("client:1", owned.windows[1].blocks[1].owner)
        org.junit.Assert.assertSame(owned, owned.withOwner("d", "client:1"))
        org.junit.Assert.assertSame(owned, owned.withOwner("missing", "client:2"))
    }

    @Test
    fun closingAPaneStaysInTheSameTabOrMovesToAnAdjacentTab() {
        val before = view(
            active = "w1",
            window("w1", focused = "a", "a"),
            window("w2", focused = "b", "b", "c", "d"),
            window("w3", focused = "e", "e"),
        )
        // Closing middle pane "c" in w2 moves to next sibling "d", not desktop's w1.
        val afterCloseMiddle = view(
            active = "w1",
            window("w1", focused = "a", "a"),
            window("w2", focused = "b", "b", "d"),
            window("w3", focused = "e", "e"),
        )
        assertEquals("d", before.fallbackBlockAfterClose("c", afterCloseMiddle))

        // Closing last pane "d" in w2 moves to preceding sibling "c", staying in w2.
        val afterCloseLast = view(
            active = "w1",
            window("w1", focused = "a", "a"),
            window("w2", focused = "b", "b", "c"),
            window("w3", focused = "e", "e"),
        )
        assertEquals("c", before.fallbackBlockAfterClose("d", afterCloseLast))

        // Closing the only pane of w3 moves to adjacent tab w2 instead of jumping to w1.
        val afterCloseTab = view(
            active = "w1",
            window("w1", focused = "a", "a"),
            window("w2", focused = "b", "b", "c", "d"),
        )
        assertEquals("b", before.fallbackBlockAfterClose("e", afterCloseTab))

        // Closing the final pane of the session has no fallback.
        val empty =
            SessionView(revision = 1, sessionId = "s", label = "s", activeWindowId = null, windows = emptyList())
        assertNull(before.fallbackBlockAfterClose("a", empty))
    }

    /** What a pane runs: the app a program reported first, else the foreground process Rex sees. */
    @Test
    fun aPaneIsNamedAfterWhatItRuns() {
        val pi = org.json.JSONObject(
            """{"foreground":{"name":"node","argv0":"pi","path":"/x/bin/node"}}""",
        )
        assertEquals("pi", foregroundProgram(pi))
        val shell = org.json.JSONObject("""{"foreground":{"name":"zsh","argv0":"-zsh","path":"/bin/zsh"}}""")
        assertEquals("zsh", foregroundProgram(shell))
        val vim = org.json.JSONObject("""{"foreground":{"name":"nvim","path":"/opt/bin/nvim"}}""")
        assertEquals("nvim", foregroundProgram(vim))
        assertNull(foregroundProgram(org.json.JSONObject("{}")))

        val gitDiff = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"/usr/bin/less"},"ancestors":[{"name":"git","argv0":"git"},{"name":"zsh","argv0":"-zsh"},{"name":"login"}]}""",
        )
        assertEquals("git", foregroundProgram(gitDiff))

        val gitDeltaPager = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"less"},"ancestors":[{"name":"delta","argv0":"delta"},{"name":"sh","argv0":"sh"},{"name":"git","argv0":"git"},{"name":"zsh","argv0":"-zsh"}]}""",
        )
        assertEquals("git", foregroundProgram(gitDeltaPager))

        val directLess = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"/usr/bin/less"},"ancestors":[{"name":"zsh","argv0":"-zsh"},{"name":"login"}]}""",
        )
        assertEquals("less", foregroundProgram(directLess))

        val directLessUnderDaemon = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"/usr/bin/less"},"ancestors":[{"name":"zsh","argv0":"-zsh"},{"name":"rex-server","argv0":"rex-server"},{"name":"systemd"}]}""",
        )
        assertEquals("less", foregroundProgram(directLessUnderDaemon))

        val directLessUnderNonLoginShell = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"less"},"ancestors":[{"name":"bash","argv0":"bash"},{"name":"tmux","argv0":"tmux"}]}""",
        )
        assertEquals("less", foregroundProgram(directLessUnderNonLoginShell))

        val directLessUnderLoginSh = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"less"},"ancestors":[{"name":"sh","argv0":"-sh"},{"name":"sshd","argv0":"sshd"}]}""",
        )
        assertEquals("less", foregroundProgram(directLessUnderLoginSh))

        val directLessUnderNonLoginShDaemon = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"less"},"ancestors":[{"name":"sh","argv0":"sh"},{"name":"rex-server","argv0":"rex-server"},{"name":"systemd"}]}""",
        )
        assertEquals("less", foregroundProgram(directLessUnderNonLoginShDaemon))

        val directLessUnderNonLoginDashTmux = org.json.JSONObject(
            """{"foreground":{"name":"less","argv0":"less"},"ancestors":[{"name":"dash","argv0":"dash"},{"name":"tmux","argv0":"tmux"}]}""",
        )
        assertEquals("less", foregroundProgram(directLessUnderNonLoginDashTmux))

        val scriptProc = org.json.JSONObject(
            """{"foreground":{"name":"node","argv0":"node","script":"/opt/bin/pi"}}""",
        )
        assertEquals("pi", foregroundProgram(scriptProc))

        val reported = ProgramRecord("", "working", null, "claude", null)
        assertEquals("claude", paneProgram(reported, "node"))
        assertEquals("node", paneProgram(null, "node"))
        assertNull(paneProgram(null, null))
    }

    @Test
    fun shellForegroundOverridesRestingStatusFromExitedAgent() {
        for (state in listOf("idle", "done", "error")) {
            val resting = ProgramRecord("", state, null, "antigravity", null)
            assertEquals("zsh", paneProgram(resting, "zsh"))
            assertEquals("fish", paneProgram(resting, "fish"))
            assertEquals("antigravity", paneProgram(resting, "node"))
            assertEquals("antigravity", paneProgram(resting, null))
            assertEquals("antigravity", paneProgram(resting, "   "))
        }
        for (state in listOf("working", "blocked")) {
            val active = ProgramRecord("", state, null, "antigravity", null)
            assertEquals("antigravity", paneProgram(active, "zsh"))
        }
    }

    /** A title a program set is kept; what a shell writes there - its next command, user@host - is not. */
    @Test
    fun onlyAProgramsOwnTitleIsShown() {
        val pi = org.json.JSONObject("""{"title":"π - rexpocket","owner":{"pid":1,"name":"node"}}""")
        assertEquals("π - rexpocket", programTitle(pi))
        val shell = org.json.JSONObject("""{"title":"( exec -a claude sleep 900; )","owner":{"pid":2,"name":"zsh"}}""")
        assertNull(programTitle(shell))
        assertNull(programTitle(org.json.JSONObject("""{"title":""}""")))
    }

    /** A program has a mark when the app knows it; aliases and paths reach the same one. */
    @Test
    fun aProgramGetsItsMark() {
        assertEquals(ProgramMark.Pi, programMark("pi"))
        assertEquals(ProgramMark.Claude, programMark("claude"))
        assertEquals(ProgramMark.Claude, programMark("Claude Code"))
        assertEquals(ProgramMark.Claude, programMark("claude-code"))
        assertEquals(ProgramMark.Antigravity, programMark("agy"))
        assertEquals(ProgramMark.Antigravity, programMark("antigravity"))
        assertEquals(ProgramMark.Antigravity, programMark("antigravity-cli"))
        assertEquals(ProgramMark.Devin, programMark("devin"))
        assertEquals(ProgramMark.Devin, programMark("devin-cli"))
        assertEquals(ProgramMark.Droid, programMark("droid"))
        assertEquals(ProgramMark.Droid, programMark("factory-droid"))
        assertEquals(ProgramMark.Droid, programMark("Factory Droid"))
        assertEquals(ProgramMark.OhMyPi, programMark("omp"))
        assertEquals(ProgramMark.OhMyPi, programMark("oh-my-pi"))
        assertEquals(ProgramMark.OhMyPi, programMark("Oh My Pi"))
        assertEquals(ProgramMark.Copilot, programMark("GitHub Copilot"))
        assertEquals(ProgramMark.Crush, programMark("crush"))
        assertEquals(ProgramMark.Grok, programMark("grok"))
        assertEquals(ProgramMark.Grok, programMark("grok-build"))
        assertEquals(ProgramMark.Amp, programMark("amp"))
        assertEquals(ProgramMark.Cline, programMark("cline"))
        assertEquals(ProgramMark.Qoder, programMark("qoder"))
        assertEquals(ProgramMark.Qoder, programMark("qodercli"))
        assertEquals(ProgramMark.Qoder, programMark("qoder-cli"))
        assertEquals(ProgramMark.Qoder, programMark("qodercn"))
        assertEquals(ProgramMark.Qoder, programMark("qoderclicn"))
        assertEquals(ProgramMark.Qwen, programMark("qwen"))
        assertEquals(ProgramMark.Qwen, programMark("qwen-code"))
        assertEquals(ProgramMark.Kimi, programMark("kimi"))
        assertEquals(ProgramMark.Kimi, programMark("kimi-code"))
        assertEquals(ProgramMark.Muse, programMark("muse"))
        assertEquals(ProgramMark.Muse, programMark("muse-code"))
        assertEquals(ProgramMark.CodeBuddy, programMark("codebuddy"))
        // The COIN-OR solver runs as cbc without reporting an agent identity.
        assertEquals(ProgramMark.Other, programMark("cbc"))
        assertEquals(ProgramMark.Trae, programMark("traecli"))
        assertEquals(ProgramMark.Trae, programMark("trae-cli"))
        assertEquals(ProgramMark.Trae, programMark("trae-agent"))
        assertEquals(ProgramMark.Trae, programMark("trae"))
        assertEquals(ProgramMark.MiniMax, programMark("mcode"))
        assertEquals(ProgramMark.MiniMax, programMark("minimax-code"))
        assertEquals(ProgramMark.MiniMax, programMark("MiniMax Code"))
        assertEquals(ProgramMark.Qoder, programMark("C:\\tools\\qoder.exe"))
        assertEquals(ProgramMark.Codex, programMark("codex"))
        assertEquals(ProgramMark.Vim, programMark("nvim"))
        assertEquals(ProgramMark.Shell, programMark("zsh"))
        assertEquals(ProgramMark.Shell, programMark("-bash"))
        assertEquals(ProgramMark.Shell, programMark(null))
        assertEquals(ProgramMark.Other, programMark("ffmpeg"))
    }

    /** Command lines name their program first; arguments or spaces in a path must not hide it. */
    @Test
    fun aCommandLineKeepsTheProgramItRuns() {
        assertEquals(ProgramMark.Claude, programMark("claude --resume"))
        assertEquals(ProgramMark.Claude, programMark("claude\t--resume"))
        assertEquals(ProgramMark.Claude, programMark("claude /Users/me/project"))
        assertEquals(ProgramMark.Claude, programMark("/usr/bin/claude /tmp/project"))
        assertEquals(ProgramMark.Vim, programMark("/usr/bin/vim /etc/hosts"))
        assertEquals(ProgramMark.Python, programMark("python.exe scripts/run.py"))
        assertEquals(ProgramMark.Qoder, programMark("C:\\Program Files\\Qoder\\qoder.exe"))
        assertEquals(ProgramMark.Droid, programMark("/Applications/Factory Droid/droid"))
        // An argument that names another program is not the program that runs.
        assertEquals(ProgramMark.Other, programMark("cat /bin/zsh"))
        assertEquals(ProgramMark.Other, programMark("/usr/bin/cat /bin/zsh"))
        assertEquals(ProgramMark.Other, programMark("/usr/bin/mytool /home/me/claude"))
        assertEquals(ProgramMark.Shell, programMark("/bin/zsh"))
        assertEquals(ProgramMark.Shell, programMark("-/bin/zsh"))
        // Nothing left once the path and the arguments are gone.
        assertEquals(ProgramMark.Shell, programMark("/"))
        assertEquals(ProgramMark.Shell, programMark(".exe"))
    }

    @Test
    fun aFallbackInitialComesFromTheExecutableNotItsPath() {
        assertEquals("F", programInitial("/usr/bin/ffmpeg"))
        assertEquals("M", programInitial("C:\\tools\\mytool.exe"))
        assertEquals("M", programInitial("/Applications/Factory Droid/mytool"))
        assertEquals("F", programInitial("ffmpeg /tmp/video.mp4"))
        assertEquals("C", programInitial("cat /bin/zsh"))
        assertEquals("F", programInitial("ffmpeg"))
        assertEquals("M", programInitial("-mytool"))
        assertEquals("", programInitial(null))
        assertEquals("", programInitial("  "))
    }

    @Test
    fun onlyTheFxAgentReportingItsIdentityGetsTheFxMark() {
        assertEquals(ProgramMark.Fx, programMark("fx", reportedApp = "fx"))
        assertEquals(ProgramMark.Fx, programMark("fx", reportedApp = " fx "))
        assertEquals(ProgramMark.Other, programMark("fx"))
    }

    @Test
    fun focusedBlockFallsBackToTheFirstPaneOfTheTab() {
        val w = window("w1", focused = null, "a", "b")
        assertEquals("a", w.focusedBlock()?.id)
        assertEquals("b", window("w1", focused = "b", "a", "b").focusedBlock()?.id)
    }

    @Test
    fun aPaneStatusIsItsMostUrgentRecord() {
        val records = listOf(record("working"), record("blocked"), record("done"))
        assertEquals("blocked", summarizeStatus(records)?.state)
        assertNull(summarizeStatus(emptyList()))
    }

    @Test
    fun countsPanesAcrossTabs() {
        val view = view(active = "w1", window("w1", focused = "a", "a", "b"), window("w2", focused = "c", "c"))
        assertEquals(3, view.allBlocks().size)
    }

    @Test
    fun aSessionListedTwiceKeepsOneRow() {
        // Rex can report the same session twice while it moves; the list is keyed by id, so a
        // repeat used to crash the screen.
        val json = org.json.JSONArray(
            """[
                {"session_id":"session:a","label":"one"},
                {"session_id":"session:b","label":"beta"},
                {"session_id":"session:a","label":"renamed"}
            ]""",
        )
        val sessions = parseSessions(json)
        assertEquals(listOf("session:a", "session:b"), sessions.map { it.id })
        assertEquals("renamed", sessions.first().label)
    }

    @Test
    fun endpointNormalizesUppercaseSchemes() {
        assertEquals("ws://box.ts.net:7297/ws", Endpoint("HTTPS://box.ts.net/").ws("/ws"))
        assertEquals("wss://box.ts.net:7297/ws", Endpoint("WS://box.ts.net:9999/old", plaintext = false).ws("/ws"))
    }

    @Test
    fun parseReportedPwdDecodesFileUrisWithSpaces() {
        assertEquals("/Users/me/My Project", parseReportedPwd("file://macbook.local/Users/me/My Project"))
        assertEquals("/Users/me/foo bar", parseReportedPwd("file:///Users/me/foo%20bar"))
        assertEquals("/Users/me/plain dir", parseReportedPwd("/Users/me/plain dir"))
        assertEquals("/home/user/c#proj", parseReportedPwd("file://host/home/user/c#proj"))
        assertEquals("/home/user/dir[1]", parseReportedPwd("file://host/home/user/dir[1]"))
        assertEquals("/home/user/a#b[2] c", parseReportedPwd("file://[::1]/home/user/a#b[2] c"))
        assertEquals("/home/user/why?dir", parseReportedPwd("file://host/home/user/why?dir"))
        assertEquals("/home/user/100%done", parseReportedPwd("file://host/home/user/100%done"))
        assertEquals("/home/user/{a}|^b", parseReportedPwd("file://host/home/user/{a}|^b"))
        assertNull(parseReportedPwd("   "))
    }

    private fun view(active: String, vararg windows: WindowInfo) =
        SessionView(revision = 1, sessionId = "s", label = "s", activeWindowId = active, windows = windows.toList())

    private fun window(id: String, focused: String?, vararg blocks: String) = WindowInfo(
        id = id,
        label = id,
        focusedBlockId = focused,
        blocks = blocks.map { BlockInfo(it, it, null, null) },
    )

    private fun record(state: String) = ProgramRecord("r", state, null, null, null)
}
