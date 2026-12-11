package app.hushmessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/**
 * Note bubble. Two hooks, both at the very start of a stock method:
 *
 *  - the bubble drawable's draw(Canvas) (LX/4ap on 588.1.0.66.98): the drawable Messenger draws behind a note's text. It is
 *    found by shape, a Drawable subclass holding a NoteBubbleStyle, and NoteBubble.beforeDraw moves its gradient when the
 *    style asks for it;
 *  - NotesCreationFragment.onViewCreated: the New note screen. NoteBubble.onNoteScreen adds the editor button to its view.
 *
 * The send side needs no hook of its own: MusicNoteLength's post hook calls NoteBubble.onPost, so a build that hooks the
 * music note send call sends the bubble too. Names below were read from 588.1.0.66.98's dex.
 */
internal const val NOTE_BUBBLE = "note_bubble"

private const val BUBBLE_EXTENSION = "Lapp/hushmessenger/extension/NoteBubble;"
private const val BUBBLE_DRAW_CALL = "$BUBBLE_EXTENSION->beforeDraw(Ljava/lang/Object;)V"
private const val BUBBLE_SCREEN_CALL = "$BUBBLE_EXTENSION->onNoteScreen(Landroid/view/View;)V"
private const val DRAWABLE_TYPE = "Landroid/graphics/drawable/Drawable;"
private const val BUBBLE_STYLE_TYPE = "Lcom/facebook/presence/note/presentation/models/NoteBubbleStyle;"
private const val NOTE_SCREEN_TYPE = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment;"
private const val CANVAS_TYPE = "Landroid/graphics/Canvas;"

private fun bubbleRefuse(method: Method, why: String): Nothing =
    throw PatchException("Messenger controls: $NOTE_BUBBLE $why in ${method.hookId()} no longer matches the tested build")

private fun Method.isBubbleDraw(): Boolean =
    name == "draw" && returnType == "V" && parameterTypes.map { it.toString() } == listOf(CANVAS_TYPE) &&
        !AccessFlags.STATIC.isSet(accessFlags) && implementation != null

private fun Method.isNoteScreenCreated(): Boolean =
    definingClass == NOTE_SCREEN_TYPE && name == "onViewCreated" &&
        parameterTypes.map { it.toString() } == listOf("Landroid/view/View;", "Landroid/os/Bundle;") &&
        !AccessFlags.STATIC.isSet(accessFlags) && implementation != null

/** Whether the method paints with a canvas path, which every bubble draw does and a stub or a wrapper does not. */
private fun Method.drawsPaths(): Boolean = implementation?.instructions?.any { instruction ->
    ((instruction as? ReferenceInstruction)?.reference as? MethodReference)?.let {
        it.definingClass == CANVAS_TYPE && it.name == "drawPath"
    } == true
} == true

/** The methods NOTE_BUBBLE hooks, by their shape on the stock builds. scripts/compat/Extras.java's noteBubble mirrors it. */
internal fun findNoteBubble(classes: Iterable<ClassDef>): List<Method> {
    val draws = mutableListOf<Method>()
    val screens = mutableListOf<Method>()
    for (cls in classes) {
        val bubble = cls.superclass == DRAWABLE_TYPE && cls.fields.any { it.type == BUBBLE_STYLE_TYPE }
        for (method in cls.methods) {
            if (bubble && method.isBubbleDraw() && method.drawsPaths()) draws += method
            if (method.isNoteScreenCreated()) screens += method
        }
    }
    return if (draws.size == 1 && screens.size == 1) draws + screens else emptyList()
}

/** Checks a hook's stock shape before anything is changed, and refuses a shape it doesn't know. */
internal fun MutableMethod.validateNoteBubble() {
    when {
        isNoteScreenCreated() -> Unit
        isBubbleDraw() && drawsPaths() -> Unit
        else -> bubbleRefuse(this, "shape")
    }
}

/** Routes the hook through NoteBubble once its shape checks out. */
internal fun MutableMethod.injectNoteBubble() {
    validateNoteBubble()
    if (isNoteScreenCreated()) addInstructions(0, "invoke-static/range {p1 .. p1}, $BUBBLE_SCREEN_CALL")
    else addInstructions(0, "invoke-static/range {p0 .. p0}, $BUBBLE_DRAW_CALL")
}
