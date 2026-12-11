package app.hushmessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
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
 *  - poster: at the repository call that sends the note's model, the model's text gets the marker. The model is only
 *    copied earlier on some paths (588.1.0.66.98 jumps over the copy for an ordinary note), so the copy is no place to hook;
 *  - viewer screens: where a received Note is turned into the player's component (Lnh), the note's text and song
 *    address are handed to the extension, which remembers the length asked for that address, and the clip length the
 *    component is built with (its field A00, a literal 30000) is replaced by what was remembered;
 *  - note screen (Ltw on 588.1.0.66.98): the screen that opens from the tray builds a progress ring button with its
 *    own literal 30000, and starts its own 30000 ms Timer that pauses the song. Both take the length from the screen's
 *    Note. Without these two the viewer's longer timer is beaten by this one and the ring ends at 30 seconds;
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

/** The post call: takes the model about to be sent and changes its text in place. */
private const val MUSIC_POST_CALL = "$EXTENSION->onPost($OBJECT)V"
private const val REPOSITORY = "Lcom/facebook/presence/note/repository/NotesRepository;"
private const val MUSIC_REMEMBER_CALL = "$EXTENSION->remember($OBJECT)V"
private const val MUSIC_LENGTH_CALL = "$EXTENSION->lengthFor(${STRING}I)I"
private const val MUSIC_CARD_CALL = "$EXTENSION->lengthOfCard($OBJECT)J"
private const val MUSIC_STOP_CALL = "$EXTENSION->lengthOfScreen($OBJECT)J"
private const val MUSIC_RING_CALL = "$EXTENSION->ringOfScreen($OBJECT)I"
private const val FUNCTION0 = "Lkotlin/jvm/functions/Function0;"
private const val TIMER = "Ljava/util/Timer;"

/** The coroutine class of the note screen's createNote, and its field holding the model that is sent. */
private const val CREATE_NOTE_TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment\$createNote\$2;"
private const val NOTE_MODEL_FIELD = "\$noteMutatorModel"

/** The received note. Its text (A0M) and song address (A0H) fields are read by name in MusicNoteLength.java. */
private const val NOTE = "Lcom/facebook/presence/api/model/Note;"

private const val PLAYER = "Lcom/facebook/presence/note/music/player/NotesMusicGrootComponent\$Companion;"
private const val STOCK_MS = 30000L

internal sealed interface MusicSite
/** The call that sends the note: its index and the register holding the model. */
internal class MusicPostSite(val at: Int, val model: Int) : MusicSite
/**
 * A viewer screen: the Note's register at its last field read before a literal 30000 goes into a new component, then
 * the store of that literal into the component: its index, the low register of the pair that holds it and the
 * register of the component.
 */
internal class MusicViewerSite(val at: Int, val note: Int, val putAt: Int, val length: Int, val card: Int) : MusicSite
/**
 * The note screen's ring button: the index of the store of the literal 30000 into it, the register of the screen being
 * rendered and the register holding the literal.
 */
internal class MusicRingSite(val at: Int, val screen: Int, val length: Int) : MusicSite
/**
 * The note screen's own stop timer: the index of Timer.schedule, the register of the screen the task is built with, the
 * low register of the delay pair and the screen's type.
 */
internal class MusicStopSite(val at: Int, val screen: Int, val length: Int, val screenType: String) : MusicSite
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
    // The repository call takes the entry point first and the model second, so the model sits two past the receiver's register.
    val at = code.indices.filter { index ->
        val call = code[index]
        val ref = (call as? ReferenceInstruction)?.reference as? MethodReference
        call.opcode == Opcode.INVOKE_INTERFACE_RANGE && ref != null && ref.definingClass == REPOSITORY &&
            ref.parameterTypes.size >= 2 && ref.parameterTypes[1].toString() == model
    }.singleOrNull() ?: return null
    if (at in jumpTargets()) return null
    return MusicPostSite(at, (code[at] as RegisterRangeInstruction).startRegister + 2)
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

private fun Instruction.methodRef() = (this as? ReferenceInstruction)?.reference as? MethodReference

private fun Method.musicStopSites(code: List<Instruction>): List<MusicStopSite> {
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val call = code[at]
        val ref = call.methodRef()
        if (call.opcode != Opcode.INVOKE_VIRTUAL || ref == null || ref.definingClass != TIMER || ref.name != "schedule" ||
            ref.parameterTypes.map { it.toString() } != listOf("Ljava/util/TimerTask;", "J")
        ) {
            return@mapNotNull null
        }
        val args = call as FiveRegisterInstruction
        val load = code.getOrNull(at - 1) ?: return@mapNotNull null
        if (load.opcode != Opcode.CONST_WIDE_16 || (load as WideLiteralInstruction).wideLiteral != STOCK_MS) return@mapNotNull null
        val low = (load as OneRegisterInstruction).registerA
        if (args.registerE != low || at in targets) return@mapNotNull null
        // The task is built with the screen as its only argument, a few instructions earlier.
        val init = (at - 2 downTo maxOf(0, at - 8)).firstOrNull {
            val made = code[it].methodRef()
            code[it].opcode == Opcode.INVOKE_DIRECT && made?.name == "<init>" && made.parameterTypes.size == 1 &&
                (code[it] as FiveRegisterInstruction).registerC == args.registerD
        } ?: return@mapNotNull null
        MusicStopSite(at, (code[init] as FiveRegisterInstruction).registerD, low,
            code[init].methodRef()!!.parameterTypes[0].toString())
    }
}

private fun Method.musicRingSites(code: List<Instruction>): List<MusicRingSite> {
    // Only a screen that holds a Note of its own can answer for the ring's length.
    if (name != "render" || code.none { it.fieldRef()?.let { f -> f.definingClass == definingClass && f.type == NOTE } == true }) {
        return emptyList()
    }
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val load = code[at]
        if (load.opcode != Opcode.CONST_16 || (load as NarrowLiteralInstruction).narrowLiteral != STOCK_MS.toInt()) return@mapNotNull null
        val value = (load as OneRegisterInstruction).registerA
        val window = at + 1..minOf(at + 10, code.lastIndex)
        val built = window.firstOrNull { code[it].opcode == Opcode.NEW_INSTANCE } ?: return@mapNotNull null
        val type = (code[built] as ReferenceInstruction).reference.toString()
        val puts = (built + 1..minOf(built + 12, code.lastIndex)).filter { code[it].fieldRef()?.definingClass == type }
        val putAt = puts.firstOrNull {
            code[it].opcode == Opcode.IPUT && code[it].fieldRef()?.type == "I" && (code[it] as TwoRegisterInstruction).registerA == value
        } ?: return@mapNotNull null
        // A ring button also takes a playing flag and a tap callback, which tells it from other 30000 holders.
        val callback = (putAt + 1..minOf(putAt + 8, code.lastIndex)).any { code[it].fieldRef()?.type == FUNCTION0 }
        if (!callback || puts.none { code[it].opcode == Opcode.IPUT_BOOLEAN }) return@mapNotNull null
        if (value > 255 || putAt in targets || (at + 1 until putAt).any { code[it].writesRegister(value) }) return@mapNotNull null
        val own = (at - 1 downTo maxOf(0, at - 20)).firstOrNull { code[it].fieldRef()?.definingClass == definingClass }
            ?: return@mapNotNull null
        val screen = (code[own] as? TwoRegisterInstruction)?.registerB ?: return@mapNotNull null
        if ((own + 1 until putAt).any { code[it].writesRegister(screen) }) return@mapNotNull null
        MusicRingSite(putAt, screen, value)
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
    return listOfNotNull(musicPostSite(code), musicPlayerSite()) + musicViewerSites(code) + musicRingSites(code) +
        musicStopSites(code)
}

internal val musicNoteMethods = methodCheck { _, method -> method.musicSites().isNotEmpty() }

/** The methods MUSIC_NOTE_LENGTH hooks, by their shape on the stock builds. scripts/compat/Extras.java's musicNoteLength mirrors it. */
internal fun findMusicNoteLength(classes: Iterable<ClassDef>): List<Method> {
    val shaped = musicNoteMethods.methods(classes)
    // One screen has the ring; a stop timer counts only when it is that same screen's.
    val ring = shaped.singleOrNull { method -> method.musicSites().any { it is MusicRingSite } } ?: return emptyList()
    // A method whose only sites are another screen's stop timers is not ours.
    val found = shaped.filter { method ->
        method.musicSites().any { it !is MusicStopSite || it.screenType == ring.definingClass }
    }
    val stops = found.flatMap { it.musicSites() }.filterIsInstance<MusicStopSite>().count { it.screenType == ring.definingClass }
    val post = found.filter { it.definingClass == CREATE_NOTE_TASK }
    val player = found.filter { it.definingClass == PLAYER }
    // The control needs its poster hook and its player hook on one build: without either, it hooks nothing.
    return if (post.size == 1 && player.size == 1 && stops == 1 && found.size > 2) found else emptyList()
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
                    invoke-static/range {v${site.model} .. v${site.model}}, $MUSIC_POST_CALL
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
            is MusicRingSite -> listOf(
                site.at to """
                    invoke-static/range {v${site.screen} .. v${site.screen}}, $MUSIC_RING_CALL
                    move-result v${site.length}
                """,
            )
            is MusicStopSite -> listOf(
                site.at to """
                    invoke-static/range {v${site.screen} .. v${site.screen}}, $MUSIC_STOP_CALL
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
