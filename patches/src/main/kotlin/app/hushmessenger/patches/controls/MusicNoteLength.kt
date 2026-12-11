package app.hushmessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/**
 * Music note length. Messenger plays every music note for 30 seconds, hardcoded in the player and in every screen that
 * builds one, and nothing the poster picks travels with the note. The chosen length rides in the note's own text as a
 * short invisible marker (see MusicNoteLength.java), so it takes three kinds of hook:
 *
 *  - poster: where the note's model is copied right before it goes to the server, the text gets the marker;
 *  - viewer screens: where a received Note is turned into the player's component (Lnh), the note's text and song
 *    address are handed to the extension, which remembers the length asked for that address, and the clip length the
 *    component is built with (its field A00, a literal 30000) is replaced by what was remembered;
 *  - player: where a clip is built with a start offset, the length argument comes from the remembered length too.
 *
 * The viewer's own stop is the part that matters most: Lnh's play action seeks to the start, plays, and schedules a
 * Timer whose delay is Lnh.A00 and whose task pauses the song. The player's clip builder gets a null start from that
 * path, so its length argument is never used there. Without the Lnh.A00 replacement a longer length plays and is cut
 * off at 30 seconds.
 *
 * Every name below is Messenger 588.1.0.66.98's and was read from that build's dex. The sites are found by shape, and a
 * shape that is not exact refuses the whole control instead of guessing. The status-music screens (LvJ and NKz on that
 * build) carry a StatusMusicElementModel and no Note text, so they are not hooked and keep 30 seconds.
 */
internal const val MUSIC_NOTE_LENGTH = "music_note_length"

private const val EXTENSION = "Lapp/hushmessenger/extension/MusicNoteLength;"
private const val OBJECT = "Ljava/lang/Object;"
private const val STRING = "Ljava/lang/String;"

/** The post call: the note's type, eight more model fields passed through untouched, then the text. */
private val MUSIC_POST_CALL = "$EXTENSION->onPost(${OBJECT.repeat(9)}$STRING)$STRING"
private const val MUSIC_REMEMBER_CALL = "$EXTENSION->remember($OBJECT)V"
private const val MUSIC_LENGTH_CALL = "$EXTENSION->lengthFor(${STRING}I)I"
private const val MUSIC_CARD_CALL = "$EXTENSION->lengthOfCard($OBJECT)J"

/** The coroutine class of the note screen's createNote, and its field holding the model that is sent. */
private const val CREATE_NOTE_TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment\$createNote\$2;"
private const val NOTE_MODEL_FIELD = "\$noteMutatorModel"
private const val NOTE_TYPE = "Lcom/facebook/presence/api/model/NoteTypeEnum;"

/** The received note. Its text (A0M) and song address (A0H) fields are read by name in MusicNoteLength.java. */
private const val NOTE = "Lcom/facebook/presence/api/model/Note;"

private const val PLAYER = "Lcom/facebook/presence/note/music/player/NotesMusicGrootComponent\$Companion;"
private const val STOCK_MS = 30000L

internal sealed interface MusicSite
/** Where the model is built: the register range holds the note's type first and the text last. */
internal class MusicPostSite(val at: Int, val first: Int, val text: Int) : MusicSite
/**
 * A viewer screen: the Note's register at its last field read before a literal 30000 goes into a new component, then
 * the store of that literal into the component: its index, the low register of the pair that holds it and the
 * register of the component.
 */
internal class MusicViewerSite(val at: Int, val note: Int, val putAt: Int, val length: Int, val card: Int) : MusicSite
/** The player's clip builder: the indexes of its song address and length parameters. */
internal class MusicPlayerSite(val address: Int, val length: Int) : MusicSite

private fun musicRefuse(method: Method, why: String): Nothing =
    throw PatchException("Messenger controls: $MUSIC_NOTE_LENGTH $why in ${method.hookId()} no longer matches the tested build")

private fun Instruction.writesRegister(register: Int): Boolean {
    if (!opcode.setsRegister() || this !is OneRegisterInstruction) return false
    return registerA == register || (opcode.setsWideRegister() && registerA + 1 == register)
}

private fun Instruction.fieldRef() = (this as? ReferenceInstruction)?.reference as? FieldReference

private fun Method.musicPostSite(code: List<Instruction>): MusicPostSite? {
    if (definingClass != CREATE_NOTE_TASK || name != "invokeSuspend") return null
    val model = code.firstNotNullOfOrNull { it.fieldRef()?.takeIf { field -> field.name == NOTE_MODEL_FIELD }?.type } ?: return null
    val at = code.indices.filter { index ->
        val call = code[index]
        val ref = (call as? ReferenceInstruction)?.reference as? MethodReference
        call.opcode == Opcode.INVOKE_DIRECT_RANGE && ref != null && ref.name == "<init>" && ref.definingClass == model
    }.singleOrNull() ?: return null
    val call = code[at] as RegisterRangeInstruction
    val params = ((code[at] as ReferenceInstruction).reference as MethodReference).parameterTypes.map { it.toString() }
    // this, then ten object fields ending at the first String, which is the note text. A long takes two registers.
    val words = 1 + params.sumOf { if (it == "J" || it == "D") 2 else 1 }
    if (call.registerCount != words || params.size < 11) return null
    if (params[1] != NOTE_TYPE || params[10] != STRING) return null
    if ((0..9).any { !params[it].startsWith("L") || params[it] == STRING }) return null
    if (at in jumpTargets()) return null
    val first = call.startRegister + 2
    return MusicPostSite(at, first, first + 9)
}

private fun Method.musicViewerSites(code: List<Instruction>): List<MusicViewerSite> {
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val load = code[at]
        if (load.opcode != Opcode.CONST_WIDE_16 || (load as WideLiteralInstruction).wideLiteral != STOCK_MS) return@mapNotNull null
        val low = (load as OneRegisterInstruction).registerA
        // The literal is stored into a field of a component built a few instructions later.
        val window = (at + 1..minOf(at + 14, code.lastIndex)).toList()
        val built = window.firstOrNull { code[it].opcode == Opcode.NEW_INSTANCE } ?: return@mapNotNull null
        val builtType = ((code[built] as ReferenceInstruction).reference).toString()
        val putAt = window.firstOrNull { index ->
            val put = code[index]
            val field = put.fieldRef()
            put.opcode == Opcode.IPUT_WIDE && field?.definingClass == builtType && field.type == "J" &&
                (put as OneRegisterInstruction).registerA == low
        } ?: return@mapNotNull null
        // The pair must still hold the literal when it is stored, and both of its registers must be reachable by move-result-wide.
        if (low > 255 || putAt in targets) return@mapNotNull null
        if ((at + 1 until putAt).any { code[it].writesRegister(low) || code[it].writesRegister(low + 1) }) return@mapNotNull null
        val card = (code[putAt] as? TwoRegisterInstruction)?.registerB ?: return@mapNotNull null
        // The note this screen shows is the register of the last Note field read before the literal. The hook goes right
        // before that read, where the register still holds the note.
        val readAt = (at - 1 downTo maxOf(0, at - 60)).firstOrNull { code[it].fieldRef()?.definingClass == NOTE } ?: return@mapNotNull null
        val note = (code[readAt] as? TwoRegisterInstruction)?.registerB ?: return@mapNotNull null
        if (readAt in targets) return@mapNotNull null
        MusicViewerSite(readAt, note, putAt, low, card)
    }
}

private fun Method.musicPlayerSite(): MusicPlayerSite? {
    if (definingClass != PLAYER || !AccessFlags.STATIC.isSet(accessFlags)) return null
    val types = parameterTypes.map { it.toString() }
    if (types.size != 7 || types[2] != "Ljava/lang/Integer;" || types.subList(3, 6).any { it != STRING } || types[6] != "I") return null
    // The song address is the second String, which the method turns into a Uri, and the length is the last argument.
    if (parameterRegister(6) > 15) return null
    return MusicPlayerSite(address = 4, length = 6)
}

/** Every hook site this method has, empty when it has none. */
internal fun Method.musicSites(): List<MusicSite> {
    val code = implementation?.instructions?.toList() ?: return emptyList()
    return listOfNotNull(musicPostSite(code), musicPlayerSite()) + musicViewerSites(code)
}

internal val musicNoteMethods = methodCheck { _, method -> method.musicSites().isNotEmpty() }

/** The methods MUSIC_NOTE_LENGTH hooks, by their shape on the stock builds. scripts/compat/Extras.java's musicNoteLength mirrors it. */
internal fun findMusicNoteLength(classes: Iterable<ClassDef>): List<Method> {
    val found = musicNoteMethods.methods(classes)
    val post = found.filter { it.definingClass == CREATE_NOTE_TASK }
    val player = found.filter { it.definingClass == PLAYER }
    // The control needs its poster hook and its player hook on one build: without either, it hooks nothing.
    return if (post.size == 1 && player.size == 1 && found.size > 2) found else emptyList()
}

/** Checks a hook's stock shape before anything is changed, and refuses a shape it doesn't know. */
internal fun MutableMethod.validateMusicNoteLength() {
    if (musicSites().isEmpty()) musicRefuse(this, "site")
}

/** Routes the hooks through MusicNoteLength once their shapes check out. */
internal fun MutableMethod.injectMusicNoteLength() {
    val sites = musicSites()
    if (sites.isEmpty()) musicRefuse(this, "site")
    val inserts = sites.flatMap { site ->
        when (site) {
            is MusicPostSite -> listOf(
                site.at to """
                    invoke-static/range {v${site.first} .. v${site.text}}, $MUSIC_POST_CALL
                    move-result-object v${site.text}
                """,
            )
            is MusicViewerSite -> listOf(
                site.at to """
                    invoke-static/range {v${site.note} .. v${site.note}}, $MUSIC_REMEMBER_CALL
                """,
                site.putAt to """
                    invoke-static/range {v${site.card} .. v${site.card}}, $MUSIC_CARD_CALL
                    move-result-wide v${site.length}
                """,
            )
            is MusicPlayerSite -> listOf(
                0 to """
                    invoke-static {p${site.address}, p${site.length}}, $MUSIC_LENGTH_CALL
                    move-result p${site.length}
                """,
            )
        }
    }
    // Every insert in one list, highest index first, so an earlier insert never moves a later one.
    inserts.sortedByDescending { it.first }.forEach { (index, smali) -> addInstructions(index, smali) }
}
