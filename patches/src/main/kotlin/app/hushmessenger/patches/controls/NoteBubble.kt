package app.hushmessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Note bubble. Three hooks. Two sit at the very start of a stock method:
 *
 *  - the bubble drawable's draw(Canvas) (LX/4ap on 588.1.0.66.98): the drawable Messenger draws behind a note's text. It is
 *    found by shape, a Drawable subclass holding a NoteBubbleStyle, and NoteBubble.beforeDraw moves its gradient when the
 *    style asks for it;
 *  - NotesCreationFragment.onViewCreated: the New note screen. NoteBubble.onNoteScreen adds the editor button to its view.
 *
 * The third is the send: in the coroutine class of the note screen's createNote, the repository call that takes the note's
 * model. Right before it, NoteBubble.onPost swaps the picked bubble into the model. The call is found by shape, and it is
 * left alone when it is a jump target, because the hook inserts code in front of it. Names below were read from
 * 588.1.0.66.98's dex.
 *
 * A fourth is for stickers: the GraphQL mutator leaves a decoration's emoji and size out, so right after it puts
 * "rotation" into the asset's input, NoteSticker.onAsset gets the input and the decoration.
 */
internal const val NOTE_BUBBLE = "note_bubble"

private const val BUBBLE_EXTENSION = "Lapp/hushmessenger/extension/NoteBubble;"
private const val BUBBLE_DRAW_CALL = "$BUBBLE_EXTENSION->beforeDraw(Ljava/lang/Object;)V"
private const val BUBBLE_SCREEN_CALL = "$BUBBLE_EXTENSION->onNoteScreen(Landroid/view/View;)V"
private const val DRAWABLE_TYPE = "Landroid/graphics/drawable/Drawable;"
private const val BUBBLE_STYLE_TYPE = "Lcom/facebook/presence/note/presentation/models/NoteBubbleStyle;"
private const val NOTE_SCREEN_TYPE = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment;"
private const val CANVAS_TYPE = "Landroid/graphics/Canvas;"
private const val BUBBLE_POST_CALL = "$BUBBLE_EXTENSION->onPost(Ljava/lang/Object;)V"
private const val CREATE_NOTE_TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment\$createNote\$2;"
private const val NOTE_MODEL_FIELD = "\$noteMutatorModel"
private const val NOTES_REPOSITORY = "Lcom/facebook/presence/note/repository/NotesRepository;"

private const val STICKER_CALL = "Lapp/hushmessenger/extension/NoteSticker;->onAsset(Ljava/lang/Object;Ljava/lang/Object;)V"
private const val GRAPHQL_MUTATOR = "Lcom/facebook/presence/note/graphql/mutator/GraphQLNotesMutator;"
private const val DECORATION_TYPE = "Lcom/facebook/presence/note/presentation/models/NotePresentationDecoration;"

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

private fun Instruction.fieldRef() = (this as? ReferenceInstruction)?.reference as? FieldReference

/**
 * The index of the repository call that sends the note's model and the register holding the model, or null unless the
 * method is the createNote coroutine's invokeSuspend with exactly one such call that nothing jumps to.
 */
private fun Method.bubblePostSite(): Pair<Int, Int>? {
    if (definingClass != CREATE_NOTE_TASK || name != "invokeSuspend") return null
    val code = implementation?.instructions?.toList() ?: return null
    val model = code.firstNotNullOfOrNull { it.fieldRef()?.takeIf { field -> field.name == NOTE_MODEL_FIELD }?.type } ?: return null
    // The repository call takes the entry point first and the model second, so the model sits two past the receiver's register.
    val at = code.indices.filter { index ->
        val call = code[index]
        val ref = (call as? ReferenceInstruction)?.reference as? MethodReference
        call.opcode == Opcode.INVOKE_INTERFACE_RANGE && ref != null && ref.definingClass == NOTES_REPOSITORY &&
            ref.parameterTypes.size >= 2 && ref.parameterTypes[1].toString() == model
    }.singleOrNull() ?: return null
    if (at in jumpTargets()) return null
    return at to (code[at] as RegisterRangeInstruction).startRegister + 2
}

/**
 * Where the sticker hook goes, with the registers holding the asset's input and its decoration: right after the "rotation"
 * put, in front of the next read from the decoration, which may reuse its register. Null unless there is exactly one.
 */
private fun Method.stickerSite(): Triple<Int, Int, Int>? {
    if (definingClass != GRAPHQL_MUTATOR) return null
    val code = implementation?.instructions?.toList() ?: return null
    val at = (1 until code.size - 1).filter { index ->
        val name = (code[index - 1] as? ReferenceInstruction)?.reference as? StringReference
        val put = (code[index] as? ReferenceInstruction)?.reference as? MethodReference
        name?.string == "rotation" && put?.name == "A0D" && code[index + 1].fieldRef()?.definingClass == DECORATION_TYPE
    }.singleOrNull() ?: return null
    val input = (code[at] as? FiveRegisterInstruction)?.registerC ?: return null
    val decoration = (code[at + 1] as? TwoRegisterInstruction)?.registerB ?: return null
    if (input > 15 || decoration > 15 || at + 1 in jumpTargets()) return null
    return Triple(at + 1, input, decoration)
}

/** The methods NOTE_BUBBLE hooks, by their shape on the stock builds. scripts/compat/Extras.java's noteBubble mirrors it. */
internal fun findNoteBubble(classes: Iterable<ClassDef>): List<Method> {
    val draws = mutableListOf<Method>()
    val screens = mutableListOf<Method>()
    val posts = mutableListOf<Method>()
    val assets = mutableListOf<Method>()
    for (cls in classes) {
        val bubble = cls.superclass == DRAWABLE_TYPE && cls.fields.any { it.type == BUBBLE_STYLE_TYPE }
        for (method in cls.methods) {
            if (bubble && method.isBubbleDraw() && method.drawsPaths()) draws += method
            if (method.isNoteScreenCreated()) screens += method
            if (method.bubblePostSite() != null) posts += method
            if (method.stickerSite() != null) assets += method
        }
    }
    return if (draws.size == 1 && screens.size == 1 && posts.size == 1 && assets.size == 1) draws + screens + posts + assets
    else emptyList()
}

/** Checks a hook's stock shape before anything is changed, and refuses a shape it doesn't know. */
internal fun MutableMethod.validateNoteBubble() {
    when {
        isNoteScreenCreated() -> Unit
        bubblePostSite() != null -> Unit
        stickerSite() != null -> Unit
        isBubbleDraw() && drawsPaths() -> Unit
        else -> bubbleRefuse(this, "shape")
    }
}

/** Routes the hook through NoteBubble once its shape checks out. */
internal fun MutableMethod.injectNoteBubble() {
    validateNoteBubble()
    val post = bubblePostSite()
    if (post != null) {
        addInstructions(post.first, "invoke-static/range {v${post.second} .. v${post.second}}, $BUBBLE_POST_CALL")
        return
    }
    val asset = stickerSite()
    if (asset != null) {
        addInstructions(asset.first, "invoke-static {v${asset.second}, v${asset.third}}, $STICKER_CALL")
        return
    }
    if (isNoteScreenCreated()) addInstructions(0, "invoke-static/range {p1 .. p1}, $BUBBLE_SCREEN_CALL")
    else addInstructions(0, "invoke-static/range {p0 .. p0}, $BUBBLE_DRAW_CALL")
}

internal const val NOTE_BUBBLE_ACTIVITY = "app.hushmessenger.extension.NoteBubbleActivity"

/** Declares the editor screen: Messenger's manifest is the one that ships, so a screen the extension adds has to be named here. */
internal fun Document.addNoteBubbleActivity() {
    val application = getElementsByTagName("application").item(0) as? Element
        ?: throw PatchException("Messenger controls: expected one application")
    application.appendChild(createElement("activity").also { screen ->
        listOf("name" to NOTE_BUBBLE_ACTIVITY, "exported" to "false", "excludeFromRecents" to "true",
            "configChanges" to "orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden",
            "windowSoftInputMode" to "adjustResize")
            .forEach { (name, value) -> screen.setAttribute("android:$name", value) }
    })
}
