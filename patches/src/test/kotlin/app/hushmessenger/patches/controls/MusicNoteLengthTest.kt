package app.hushmessenger.patches.controls

import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val MN_TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment\$createNote\$2;"
private const val MN_MODEL = "LX/Ld0;"
private const val MN_PLAYER = "Lcom/facebook/presence/note/music/player/NotesMusicGrootComponent\$Companion;"
private const val MN_NOTE = "Lcom/facebook/presence/api/model/Note;"
private const val MN_VIEWER = "LX/LoB;"
private const val MN_COMPONENT = "LX/Lnh;"
private const val MN_TYPE = "Lcom/facebook/presence/api/model/NoteTypeEnum;"
private const val MN_STR = "Ljava/lang/String;"
private const val MN_INIT_PARAMS = "Lcom/facebook/presence/api/model/GIFMetadata;" + MN_TYPE +
    "Lcom/facebook/presence/note/presentation/models/NotePresentation;" +
    "Lcom/facebook/presence/note/settings/model/NotesAudienceControlType;" +
    "Lcom/facebook/xapp/messaging/capability/vector/Capabilities;" +
    "Ljava/lang/Boolean;Ljava/lang/Integer;Ljava/lang/Long;Ljava/lang/Long;Ljava/lang/Long;" +
    MN_STR + MN_STR + MN_STR + MN_STR + MN_STR + MN_STR + MN_STR + MN_STR + MN_STR +
    "Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;JZZZ"

internal const val SYNTHETIC_MUSIC_POST = "$MN_TASK->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;"
internal const val SYNTHETIC_MUSIC_VIEWER = "$MN_VIEWER->render(LX/2Gk;)LX/1Jx;"
internal const val SYNTHETIC_MUSIC_PLAYER =
    "$MN_PLAYER->A01(Lcom/facebook/auth/usersession/FbUserSession;LX/8vZ;Ljava/lang/Integer;$MN_STR$MN_STR${MN_STR}I)LX/AZb;"

private fun mnPostBody(params: String = MN_INIT_PARAMS, registers: String = "{v17 .. v45}") = """
    iget-object v8, p0, $MN_TASK->${'$'}noteMutatorModel:$MN_MODEL
    new-instance v8, $MN_MODEL
    invoke-direct/range $registers, $MN_MODEL-><init>($params)V
    invoke-interface/range {v17 .. v22}, Lcom/facebook/presence/note/repository/NotesRepository;->Fkq(Lcom/facebook/analytics/structuredlogger/enums/MsgrNoteEntryPoint;${MN_MODEL}Lcom/facebook/presence/note/settings/model/NotesAudienceControlType;${MN_STR}LX/5Bx;)Ljava/lang/Object;
    return-object v8
""".trimIndent()

private fun mnViewerBody(literal: String = "const-wide/16 v3, 0x7530", note: String = "v5", between: String = "") = """
    iget-wide v3, $note, $MN_NOTE->A09:J
    iget-object v6, $note, $MN_NOTE->A0H:$MN_STR
    iget-wide v8, $note, $MN_NOTE->A08:J
    $literal
    $between
    new-instance v10, $MN_COMPONENT
    iput-wide v3, v10, $MN_COMPONENT->A00:J
    return-object v10
""".trimIndent()

private const val MN_PLAYER_BODY = """
    add-int/2addr p6, p6
    return-object p0
"""

private const val MN_SCREEN = "LX/Ltw;"
private const val MN_RING = "LX/Lwe;"
private const val MN_EFFECT = "LX/L9f;"
internal const val SYNTHETIC_MUSIC_RING = "$MN_SCREEN->render(LX/2Gk;)LX/1Jx;"
internal const val SYNTHETIC_MUSIC_STOP = "$MN_EFFECT->invoke()Ljava/lang/Object;"

private val mnRingBody = """
    iget-object v9, p0, $MN_SCREEN->A06:$MN_NOTE
    const/16 v3, 0x7530
    new-instance v1, $MN_RING
    iput v3, v1, $MN_RING->A00:I
    iput-boolean v5, v1, $MN_RING->A04:Z
    iput-object v4, v1, $MN_RING->A03:Lkotlin/jvm/functions/Function0;
    return-object v1
""".trimIndent()

private val mnStopBody = """
    new-instance v2, LX/NFd;
    invoke-direct {v2, v5}, LX/NFd;-><init>($MN_SCREEN)V
    const-wide/16 v0, 0x7530
    invoke-virtual {v3, v2, v0, v1}, Ljava/util/Timer;->schedule(Ljava/util/TimerTask;J)V
    return-object v2
""".trimIndent()

private fun mnMethod(id: String, body: String, registers: Int, static: Boolean = false) =
    fixtureMethod(id, body, registers = registers, flags = AccessFlags.PUBLIC.value or (if (static) AccessFlags.STATIC.value else 0))

/** The three kinds of hook as the stock build writes them. */
internal fun musicNoteLengthFixture(): List<MutableClass> = listOf(
    fixtureClass(MN_TASK, listOf(mnMethod(SYNTHETIC_MUSIC_POST, mnPostBody(), 46))),
    fixtureClass(MN_VIEWER, listOf(mnMethod(SYNTHETIC_MUSIC_VIEWER, mnViewerBody(), 16))),
    fixtureClass(MN_PLAYER, listOf(mnMethod(SYNTHETIC_MUSIC_PLAYER, MN_PLAYER_BODY, 9, static = true))),
    fixtureClass(MN_SCREEN, listOf(mnMethod(SYNTHETIC_MUSIC_RING, mnRingBody, 16))),
    fixtureClass(MN_EFFECT, listOf(mnMethod(SYNTHETIC_MUSIC_STOP, mnStopBody, 8))),
)

private fun List<MutableClass>.mnMethod(id: String): MutableMethod = flatMap { it.methods }.single { it.hookId() == id }

class MusicNoteLengthTest {
    @Test fun theFinderAndItsMirrorTakeTheStockHooks() {
        val expected = setOf(
            SYNTHETIC_MUSIC_POST, SYNTHETIC_MUSIC_VIEWER, SYNTHETIC_MUSIC_PLAYER, SYNTHETIC_MUSIC_RING, SYNTHETIC_MUSIC_STOP,
        )
        assertEquals(expected, findMusicNoteLength(musicNoteLengthFixture()).map { it.hookId() }.toSet())
        assertEquals(expected, mirroredControls(musicNoteLengthFixture()).getValue(MUSIC_NOTE_LENGTH).map { it.hookId() }.toSet())
    }

    @Test fun thePostHookTakesTheModelRightBeforeItIsSent() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_POST)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        val call = code.first { it.opcode == Opcode.INVOKE_STATIC_RANGE }
        assertTrue((call as ReferenceInstruction).reference.toString().endsWith("MusicNoteLength;->onPost(Ljava/lang/Object;)V"))
        assertEquals(Opcode.INVOKE_INTERFACE_RANGE, code[code.indexOf(call) + 1].opcode)
    }

    @Test fun theViewerHookGoesBeforeTheNoteIsRead() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_VIEWER)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        val call = code.indexOfFirst { it.opcode == Opcode.INVOKE_STATIC_RANGE }
        assertTrue((code[call] as ReferenceInstruction).reference.toString().endsWith("->remember(Ljava/lang/Object;)V"))
        val read = code[call + 1] as ReferenceInstruction
        assertEquals(Opcode.IGET_WIDE, read.opcode)
        assertTrue(read.reference.toString().endsWith("->A08:J"))
    }

    @Test fun theViewerHookReplacesTheClipLengthTheComponentIsBuiltWith() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_VIEWER)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        val put = code.indexOfFirst { it.opcode == Opcode.IPUT_WIDE && (it as ReferenceInstruction).reference.toString().endsWith("->A00:J") }
        assertTrue(put >= 2)
        assertEquals(Opcode.MOVE_RESULT_WIDE, code[put - 1].opcode)
        assertEquals(Opcode.INVOKE_STATIC_RANGE, code[put - 2].opcode)
        assertTrue((code[put - 2] as ReferenceInstruction).reference.toString().endsWith("->lengthOfCard(Ljava/lang/Object;)J"))
    }

    @Test fun aViewerThatChangesTheLiteralBeforeItIsStoredIsLeftAlone() {
        val method = mnMethod(SYNTHETIC_MUSIC_VIEWER, mnViewerBody(between = "const/4 v4, 0x1"), 16)
        fixtureClass(MN_VIEWER, listOf(method))
        assertTrue(method.musicSites().isEmpty())
    }

    @Test fun thePlayerHookReplacesTheLengthArgument() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_PLAYER)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        assertTrue((code[0] as ReferenceInstruction).reference.toString().endsWith("->lengthFor(Ljava/lang/String;I)I"))
        assertEquals(Opcode.MOVE_RESULT, code[1].opcode)
    }

    @Test fun theRingHookReplacesTheLengthTheButtonIsBuiltWith() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_RING)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        val put = code.indexOfFirst { it.opcode == Opcode.IPUT }
        assertEquals(Opcode.MOVE_RESULT, code[put - 1].opcode)
        assertTrue((code[put - 2] as ReferenceInstruction).reference.toString().endsWith("->ringOfScreen(Ljava/lang/Object;)I"))
    }

    @Test fun theStopHookReplacesTheScreensTimerDelay() {
        val method = musicNoteLengthFixture().mnMethod(SYNTHETIC_MUSIC_STOP)
        method.injectMusicNoteLength()
        val code = method.implementation!!.instructions.toList()
        val call = code.indexOfFirst { it.opcode == Opcode.INVOKE_VIRTUAL }
        assertEquals(Opcode.MOVE_RESULT_WIDE, code[call - 1].opcode)
        assertTrue((code[call - 2] as ReferenceInstruction).reference.toString().endsWith("->lengthOfScreen(Ljava/lang/Object;)J"))
    }

    @Test fun aChangedPostCallIsRefused() {
        val body = mnPostBody().replace("NotesRepository;->", "OtherRepository;->")
        val changed = listOf(fixtureClass(MN_TASK, listOf(mnMethod(SYNTHETIC_MUSIC_POST, body, 46))))
        assertTrue(changed.flatMap { it.methods }.single().musicSites().isEmpty())
    }

    @Test fun aViewerWithoutTheLiteralIsLeftAlone() {
        val body = mnViewerBody(literal = "const-wide/16 v3, 0x3a98")
        val method = mnMethod(SYNTHETIC_MUSIC_VIEWER, body, 16)
        fixtureClass(MN_VIEWER, listOf(method))
        assertTrue(method.musicSites().isEmpty())
    }
}
