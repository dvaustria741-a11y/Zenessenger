package app.hushmessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * Lyrics on music notes. One hook, at the very start of the factory that builds the music note's snippet editor
 * (MusicNotesSnippetEditorFragment.A03 on 588.1.0.66.98). The factory's second-to-last parameter is the boolean it files
 * under "arg_can_select_lyrics", which is what makes the editor offer the lyrics picker. NoteLyrics.force turns it on when
 * the switch is on. The method is found by shape: a static factory returning its own class, taking (..., long, boolean,
 * boolean), whose one "arg_can_select_lyrics" string is followed by the putBoolean that files that parameter. Names were
 * read from 588.1.0.66.98's dex. Whether the lyrics then reach other people is Facebook's call.
 */
internal const val NOTE_LYRICS = "note_lyrics"

private const val LYRICS_FORCE_CALL = "Lapp/hushmessenger/extension/NoteLyrics;->force(Z)Z"
private const val SNIPPET_EDITOR_TYPE = "Lcom/facebook/presence/note/music/snippeteditor/MusicNotesSnippetEditorFragment;"
private const val CAN_SELECT_LYRICS_KEY = "arg_can_select_lyrics"

private fun lyricsRefuse(method: Method, why: String): Nothing =
    throw PatchException("Messenger controls: $NOTE_LYRICS $why in ${method.hookId()} no longer matches the tested build")

private fun Method.isSnippetEditorFactory(): Boolean {
    val types = parameterTypes.map { it.toString() }
    return definingClass == SNIPPET_EDITOR_TYPE && returnType == SNIPPET_EDITOR_TYPE && AccessFlags.STATIC.isSet(accessFlags) &&
        implementation != null && types.size >= 3 && types.takeLast(3) == listOf("J", "Z", "Z")
}

/** How many registers the parameters take; a long takes two. */
private fun Method.parameterRegisters(): Int = parameterTypes.sumOf { if (it.toString() == "J" || it.toString() == "D") 2 else 1 }

/**
 * The number of the parameter that says whether lyrics can be picked (the first of the two trailing booleans), or null
 * unless the method files exactly that parameter under the lyrics key.
 */
private fun Method.canSelectLyricsParameter(): Int? {
    if (!isSnippetEditorFactory()) return null
    val code = implementation?.instructions?.toList() ?: return null
    val keyAt = code.indices.filter { index ->
        val instruction = code[index]
        (instruction.opcode == Opcode.CONST_STRING || instruction.opcode == Opcode.CONST_STRING_JUMBO) &&
            ((instruction as? ReferenceInstruction)?.reference as? StringReference)?.string == CAN_SELECT_LYRICS_KEY
    }.singleOrNull() ?: return null
    val put = code.getOrNull(keyAt + 1) as? FiveRegisterInstruction ?: return null
    val ref = (put as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    val parameter = parameterRegisters() - 2
    val register = implementation!!.registerCount - 2
    val keyRegister = (code[keyAt] as? OneRegisterInstruction)?.registerA ?: return null
    if (ref.name != "putBoolean" || put.registerCount != 3 || put.registerD != keyRegister || put.registerE != register) return null
    return parameter
}

/** The methods NOTE_LYRICS hooks, by their shape on the stock builds. scripts/compat/Extras.java's noteLyrics mirrors it. */
internal fun findNoteLyrics(classes: Iterable<ClassDef>): List<Method> {
    val factories = classes.flatMap { cls -> cls.methods.filter { it.canSelectLyricsParameter() != null } }
    return if (factories.size == 1) factories else emptyList()
}

/** Checks a hook's stock shape before anything is changed, and refuses a shape it doesn't know. */
internal fun MutableMethod.validateNoteLyrics() {
    if (canSelectLyricsParameter() == null) lyricsRefuse(this, "factory")
}

/** Routes the "can select lyrics" parameter through NoteLyrics.force once its shape checks out. */
internal fun MutableMethod.injectNoteLyrics() {
    validateNoteLyrics()
    val parameter = "p${canSelectLyricsParameter()}"
    addInstructions(0, "invoke-static/range {$parameter .. $parameter}, $LYRICS_FORCE_CALL\nmove-result $parameter")
}
