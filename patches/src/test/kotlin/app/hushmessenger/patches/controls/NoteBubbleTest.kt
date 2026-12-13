package app.hushmessenger.patches.controls

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val NB_HOST = "LX/BubbleDrawable;"
private const val NB_SCREEN = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment;"
private const val NB_STYLE = "Lcom/facebook/presence/note/presentation/models/NoteBubbleStyle;"
internal const val SYNTHETIC_NOTE_BUBBLE = "$NB_HOST->draw(Landroid/graphics/Canvas;)V"
internal const val SYNTHETIC_NOTE_BUBBLE_SCREEN = "$NB_SCREEN->onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V"

private const val NB_TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment\$createNote\$2;"
private const val NB_MODEL = "LX/Ld0;"
internal const val SYNTHETIC_NOTE_BUBBLE_POST = "$NB_TASK->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;"

private fun nbPostBody(calls: Int = 1) = """
    iget-object v8, p0, $NB_TASK->${'$'}noteMutatorModel:$NB_MODEL
    ${List(calls) { "invoke-interface/range {v17 .. v22}, Lcom/facebook/presence/note/repository/NotesRepository;->Fkq(Lcom/facebook/analytics/structuredlogger/enums/MsgrNoteEntryPoint;${NB_MODEL}Lcom/facebook/presence/note/settings/model/NotesAudienceControlType;Ljava/lang/String;LX/5Bx;)Ljava/lang/Object;" }.joinToString("\n    ")}
    return-object v8
""".trimIndent()

private fun nbPost(body: String = nbPostBody()) = fixtureMethod(SYNTHETIC_NOTE_BUBBLE_POST, body, 46)

private const val NB_DRAW_BODY = """
    invoke-virtual {p1, v0, v1}, Landroid/graphics/Canvas;->drawPath(Landroid/graphics/Path;Landroid/graphics/Paint;)V
    return-void
"""

private fun nbDraw(id: String = SYNTHETIC_NOTE_BUBBLE, body: String = NB_DRAW_BODY, flags: Int = AccessFlags.PUBLIC.value) =
    fixtureMethod(id, body, 4, flags)

private fun nbScreen(id: String = SYNTHETIC_NOTE_BUBBLE_SCREEN, flags: Int = AccessFlags.PUBLIC.value) =
    fixtureMethod(id, "return-void", 4, flags)

private const val NB_MUTATOR = "Lcom/facebook/presence/note/graphql/mutator/GraphQLNotesMutator;"
internal const val SYNTHETIC_NOTE_BUBBLE_ASSET = "$NB_MUTATOR->A00()V"

private const val NB_ASSET_BODY = """
    const-string v8, "rotation"
    invoke-virtual {v10, v8, v14}, Lcom/facebook/graphql/calls/GraphQlCallInput;->A0D(Ljava/lang/String;Ljava/lang/Double;)V
    iget-object v11, v11, Lcom/facebook/presence/note/presentation/models/NotePresentationDecoration;->A07:Ljava/lang/Integer;
    return-void
"""

private fun nbAsset() = fixtureMethod(SYNTHETIC_NOTE_BUBBLE_ASSET, NB_ASSET_BODY, 16)

private fun nbMutator() = fixtureClass(NB_MUTATOR, listOf(nbAsset()))

private fun nbStyleField(type: String) =
    ImmutableField(type, "A0C", NB_STYLE, AccessFlags.PUBLIC.value or AccessFlags.FINAL.value, null, null, null)

private fun nbDrawable(draw: MutableMethod = nbDraw(), superclass: String = "Landroid/graphics/drawable/Drawable;",
    styled: Boolean = true): MutableClass =
    fixtureClass(NB_HOST, listOf(draw), superclass = superclass, extraFields = if (styled) listOf(nbStyleField(NB_HOST)) else emptyList())

/** The hooks as the stock build writes them: the bubble drawable's draw, the New note screen's onViewCreated and the send call. */
internal fun noteBubbleFixture(): List<MutableClass> =
    listOf(nbDrawable(), fixtureClass(NB_SCREEN, listOf(nbScreen())), fixtureClass(NB_TASK, listOf(nbPost())), nbMutator())

class NoteBubbleTest {
    private fun ids(classes: List<MutableClass>) =
        mirroredControls(classes).getValue(NOTE_BUBBLE).map { it.hookId() }.toSet()

    @Test fun theFinderAndItsMirrorTakeTheStockHooks() {
        assertEquals(setOf(SYNTHETIC_NOTE_BUBBLE, SYNTHETIC_NOTE_BUBBLE_SCREEN, SYNTHETIC_NOTE_BUBBLE_POST, SYNTHETIC_NOTE_BUBBLE_ASSET),
            ids(noteBubbleFixture()))
    }

    @Test fun aDrawableWithoutTheStyleIsNotTheBubble() {
        assertEquals(emptySet(), ids(listOf(nbDrawable(styled = false), fixtureClass(NB_SCREEN, listOf(nbScreen())), fixtureClass(NB_TASK, listOf(nbPost())))))
    }

    @Test fun aNonDrawableHolderIsNotTheBubble() {
        assertEquals(emptySet(), ids(listOf(nbDrawable(superclass = "Ljava/lang/Object;"), fixtureClass(NB_SCREEN, listOf(nbScreen())), fixtureClass(NB_TASK, listOf(nbPost())))))
    }

    @Test fun aDrawThatPaintsNoPathIsNotTheBubble() {
        val plain = nbDraw(body = "return-void")
        assertEquals(emptySet(), ids(listOf(nbDrawable(draw = plain), fixtureClass(NB_SCREEN, listOf(nbScreen())), fixtureClass(NB_TASK, listOf(nbPost())))))
    }

    @Test fun twoBubbleDrawablesRefuseTheControl() {
        val other = fixtureClass("LX/OtherBubble;", listOf(nbDraw("LX/OtherBubble;->draw(Landroid/graphics/Canvas;)V")),
            superclass = "Landroid/graphics/drawable/Drawable;", extraFields = listOf(nbStyleField("LX/OtherBubble;")))
        assertEquals(emptySet(), ids(noteBubbleFixture() + other))
    }

    @Test fun theDrawHookGoesFirstAndPassesTheDrawable() {
        val draw = nbDraw()
        injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(draw)))
        val first = draw.implementation!!.instructions.first() as ReferenceInstruction
        assertEquals("Lapp/hushmessenger/extension/NoteBubble;->beforeDraw(Ljava/lang/Object;)V", first.reference.toString())
    }

    @Test fun theScreenHookGoesFirstAndPassesTheView() {
        val screen = nbScreen()
        injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(screen)))
        val first = screen.implementation!!.instructions.first() as ReferenceInstruction
        assertEquals("Lapp/hushmessenger/extension/NoteBubble;->onNoteScreen(Landroid/view/View;)V", first.reference.toString())
    }

    @Test fun theSendHookGoesRightBeforeTheRepositoryCall() {
        val post = nbPost()
        injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(post)))
        val code = post.implementation!!.instructions.toList()
        val at = code.indexOfFirst { it.opcode == Opcode.INVOKE_INTERFACE_RANGE }
        assertEquals("Lapp/hushmessenger/extension/NoteBubble;->onPost(Ljava/lang/Object;)V",
            (code[at - 1] as ReferenceInstruction).reference.toString())
    }

    @Test fun theStickerHookGoesBeforeTheDecorationRegisterIsReused() {
        val asset = nbAsset()
        injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(asset)))
        val code = asset.implementation!!.instructions.toList()
        val at = code.indexOfFirst { it.opcode == Opcode.IGET_OBJECT }
        assertEquals("Lapp/hushmessenger/extension/NoteSticker;->onAsset(Ljava/lang/Object;Ljava/lang/Object;)V",
            (code[at - 1] as ReferenceInstruction).reference.toString())
    }

    @Test fun twoSendCallsRefuseTheControl() {
        val two = fixtureClass(NB_TASK, listOf(nbPost(nbPostBody(calls = 2))))
        assertEquals(emptySet(), ids(listOf(nbDrawable(), fixtureClass(NB_SCREEN, listOf(nbScreen())), two)))
    }

    @Test fun aChangedShapeIsRefusedBeforeAnythingIsInserted() {
        val static = nbDraw(flags = AccessFlags.PUBLIC.value or AccessFlags.STATIC.value)
        assertFailsWith<PatchException> { injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(static))) }
        val moved = nbScreen("$NB_SCREEN->onViewCreated(Landroid/view/View;)V")
        assertFailsWith<PatchException> { injectControl(NOTE_BUBBLE, mapOf(NOTE_BUBBLE to listOf(moved))) }
    }
}
