package app.hushmessenger.patches.controls

import app.hushmessenger.patches.MessengerTarget
import app.hushmessenger.patches.messengerClasses
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

/**
 * Notes music clip length. Messenger plays and edits a note's song as a 30 second window, and the number lives in two
 * places that matter here:
 *
 *  - the clip editor (the sheet with the dimmed length circle and the trim window) starts every note at 30000 ms, in
 *    a field of its own that its onCreate reads back out of the fragment arguments, and
 *  - the player factory turns an int into the end of the play window (start + that int), and every Notes music view,
 *    the editor's preview and the viewers alike, passes the stock 30000 into it.
 *
 * Both are classes whose names Messenger doesn't obfuscate; only their members are. Everything is therefore found from
 * those two classes and from MusicData, the track model the editor holds, and refused unless it matches exactly.
 *
 * Seen on 588.1.0.66.98 (347617499) only. Not known to the code, and so checked on a phone: whether MusicData's second
 * long is the track length in ms (it is built from an int getter of the track's GraphQL model), and which `arg_product`
 * value is Notes (1: it is what the Notes screen puts in the picker's arguments).
 */
internal const val NOTE_MUSIC_CLIP = "note_music_clip"

private const val NMC_EXTENSION = "Lapp/hushmessenger/extension/NoteMusicClip;"
private const val NMC_EDITOR = "Lcom/facebook/presence/note/music/snippeteditor/MusicNotesSnippetEditorFragment;"
private const val NMC_MUSIC_DATA = "Lcom/facebook/presence/note/music/musicpicker/model/MusicData;"
private const val NMC_PLAYER = "Lcom/facebook/presence/note/music/player/NotesMusicGrootComponent\$Companion;"
private const val NMC_VIDEO_SOURCE = "Lcom/facebook/video/engine/api/VideoDataSource;"
private const val NMC_USER_SESSION = "Lcom/facebook/auth/usersession/FbUserSession;"
private const val NMC_BUNDLE = "Landroid/os/Bundle;"
private const val NMC_BASE_BUNDLE = "Landroid/os/BaseBundle;"
private const val NMC_STRING = "Ljava/lang/String;"
private const val NMC_LONG = "Ljava/lang/Long;"
private const val NMC_LIST = "Ljava/util/List;"
private const val NMC_STOCK_MS = 30_000L
private const val NMC_START_ARGUMENT = "arg_start_time_ms"
private const val NMC_PRODUCT_ARGUMENT = "arg_product"

/** The MusicData constructor's parameters, as the build writes them: three Longs, eight Strings, a List, two longs, three flags. */
private val NMC_MUSIC_DATA_PARAMS = List(3) { NMC_LONG } + List(8) { NMC_STRING } + NMC_LIST + listOf("J", "J", "Z", "Z", "Z")

private const val NMC_NOTE = "Lcom/facebook/presence/api/model/Note;"
private const val NMC_TIMER = "Ljava/util/Timer;"
private const val NMC_FUNCTION0 = "Lkotlin/jvm/functions/Function0;"

/** A literal 30000 on its way into a viewer screen: [at] is the instruction that consumes it, [register] its (first) register. */
internal class NmcSite(val method: Method, val at: Int, val register: Int, val wide: Boolean)

/** Where the hooks go, and the names the extension needs from this build. */
internal class NoteMusicClipPlan(
    val onCreate: Method,
    val returnAt: Int,
    val layout: String,
    val player: Method,
    val playerRegister: Int,
    val sites: List<NmcSite>,
)

private fun Instruction.nmcField(): FieldReference? = (this as? ReferenceInstruction)?.reference as? FieldReference
private fun Instruction.nmcMethod(): MethodReference? = (this as? ReferenceInstruction)?.reference as? MethodReference
private fun Instruction.nmcString(): String? = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string
private fun Instruction.nmcType(): String? = ((this as? ReferenceInstruction)?.reference as? TypeReference)?.type

private fun nmcRefuse(what: String): Nothing =
    throw PatchException("Note music clip: $what no longer matches the tested build")

private fun Method.nmcParameters() = parameterTypes.map { it.toString() }

private fun Method.nmcCode(): List<Instruction> = implementation?.instructions?.toList() ?: nmcRefuse("$definingClass->$name has no body")

/** The one name in [names], or a refusal that says what was looked for and how many were found. */
private fun nmcSingle(what: String, names: Collection<String>): String {
    val distinct = names.distinct()
    if (distinct.size != 1) throw PatchException("Note music clip: expected 1 $what, found ${distinct.size}: ${distinct.take(5)}")
    return distinct.single()
}

private fun Method.nmcIsStatic() = AccessFlags.STATIC.isSet(accessFlags)

/** The editor's field that onCreate fills from the fragment arguments with getLong, and the constructor starts at 30000. */
private fun nmcDurationField(editor: ClassDef, onCreate: Method, code: List<Instruction>, thisRegister: Int): String {
    val read = mutableListOf<String>()
    for (i in 0 until code.size - 2) {
        val call = code[i].nmcMethod() ?: continue
        if (code[i].opcode != Opcode.INVOKE_VIRTUAL || call.definingClass != NMC_BASE_BUNDLE || call.name != "getLong" ||
            call.parameterTypes.map { it.toString() } != listOf(NMC_STRING) || call.returnType != "J"
        ) continue
        val result = code[i + 1]
        val store = code[i + 2]
        if (result.opcode != Opcode.MOVE_RESULT_WIDE || store.opcode != Opcode.IPUT_WIDE) continue
        val field = store.nmcField() ?: continue
        if (field.definingClass != NMC_EDITOR || field.type != "J") continue
        if ((store as TwoRegisterInstruction).registerA != (result as OneRegisterInstruction).registerA) continue
        if (store.registerB != thisRegister) continue
        read += field.name
    }
    val name = nmcSingle("editor duration field read with getLong", read)

    val constructors = editor.methods.filter { it.name == "<init>" && it.nmcParameters().isEmpty() && it.implementation != null }
    if (constructors.size != 1) nmcRefuse("the editor's constructor")
    val init = constructors.single().nmcCode()
    val stock = (0 until init.size - 1).filter { i ->
        val load = init[i]
        val store = init[i + 1]
        load.opcode == Opcode.CONST_WIDE_16 && (load as WideLiteralInstruction).wideLiteral == NMC_STOCK_MS &&
            store.opcode == Opcode.IPUT_WIDE && store.nmcField()?.name == name &&
            (store as OneRegisterInstruction).registerA == (load as OneRegisterInstruction).registerA
    }
    if (stock.size != 1) nmcRefuse("the editor's stock $NMC_STOCK_MS ms default for $name")
    return name
}

private fun nmcEditorFields(onCreate: Method, code: List<Instruction>, durationName: String): Triple<String, String, Int> {
    val objectStores = code.withIndex().filter { (_, insn) ->
        insn.opcode == Opcode.IPUT_OBJECT && insn.nmcField()?.definingClass == NMC_EDITOR
    }
    val music = nmcSingle(
        "editor MusicData field",
        objectStores.mapNotNull { (_, insn) -> insn.nmcField()?.takeIf { it.type == NMC_MUSIC_DATA }?.name },
    )
    val startMarks = code.indices.filter { code[it].nmcString() == NMC_START_ARGUMENT }
    if (startMarks.size != 1) nmcRefuse("the \"$NMC_START_ARGUMENT\" read in the editor's onCreate")
    val longStores = objectStores.filter { (_, insn) -> insn.nmcField()?.type == NMC_LONG }
    val start = nmcSingle("editor start-time Long field", longStores.mapNotNull { (_, insn) -> insn.nmcField()?.name })
    if (longStores.any { it.index < startMarks.single() }) nmcRefuse("the order of the start-time read")
    if (code.count { it.nmcString() == NMC_PRODUCT_ARGUMENT } != 1) nmcRefuse("the \"$NMC_PRODUCT_ARGUMENT\" read in the editor's onCreate")
    val returns = code.indices.filter { code[it].opcode == Opcode.RETURN_VOID }
    if (returns.size != 1) nmcRefuse("the single return of the editor's onCreate (found ${returns.size})")
    if (durationName == music || durationName == start) nmcRefuse("the editor's field names")
    return Triple(music, start, returns.single())
}

/** The field a MusicData constructor parameter ends up in, whether it is stored directly or through a wide move. */
private fun nmcMusicField(code: List<Instruction>, register: Int): String {
    val names = mutableListOf<String>()
    for (i in code.indices) {
        val insn = code[i]
        if (insn.opcode == Opcode.IPUT_WIDE && (insn as OneRegisterInstruction).registerA == register) {
            insn.nmcField()?.takeIf { it.definingClass == NMC_MUSIC_DATA && it.type == "J" }?.let { names += it.name }
        }
        if (insn.opcode == Opcode.MOVE_WIDE_FROM16 && (insn as TwoRegisterInstruction).registerB == register && i + 1 < code.size) {
            val store = code[i + 1]
            if (store.opcode == Opcode.IPUT_WIDE && (store as OneRegisterInstruction).registerA == insn.registerA) {
                store.nmcField()?.takeIf { it.definingClass == NMC_MUSIC_DATA && it.type == "J" }?.let { names += it.name }
            }
        }
    }
    return nmcSingle("MusicData field stored from register v$register", names)
}

/** MusicData's second long, the one built from the track's int getter. The first long is the track's id. */
private fun nmcLengthField(classes: Iterable<ClassDef>): String {
    val data = classes.filter { it.type == NMC_MUSIC_DATA }.singleOrNull() ?: nmcRefuse("the MusicData class")
    val constructors = data.methods.filter { it.name == "<init>" && it.nmcParameters() == NMC_MUSIC_DATA_PARAMS }
    if (constructors.size != 1) nmcRefuse("the MusicData constructor")
    val init = constructors.single()
    val code = init.nmcCode()
    // this, three Longs, eight Strings, a List, then the two longs of two registers each
    val first = init.implementation!!.registerCount - 20 + 13
    val id = nmcMusicField(code, first)
    val length = nmcMusicField(code, first + 2)
    if (id == length) nmcRefuse("MusicData's two long fields")
    return length
}

private fun nmcPlayer(classes: Iterable<ClassDef>): Pair<Method, Int> {
    val companion = classes.filter { it.type == NMC_PLAYER }.singleOrNull() ?: nmcRefuse("the Notes music player class")
    val factories = companion.methods.filter { method ->
        val params = method.nmcParameters()
        if (!method.nmcIsStatic() || method.implementation == null || params.size != 7) return@filter false
        if (params[0] != NMC_USER_SESSION || params[2] != "Ljava/lang/Integer;" || params[6] != "I") return@filter false
        if (params.subList(3, 6).any { it != NMC_STRING } || method.returnType == "V" || method.returnType.length == 1) return@filter false
        val code = method.nmcCode()
        val last = method.implementation!!.registerCount - 1
        code.any { it.opcode == Opcode.NEW_INSTANCE && it.nmcType() == NMC_VIDEO_SOURCE } &&
            code.any { it.opcode == Opcode.ADD_INT_2ADDR && (it as TwoRegisterInstruction).registerB == last }
    }
    if (factories.size != 1) throw PatchException("Note music clip: expected 1 player window factory, found ${factories.size}")
    val factory = factories.single()
    val register = factory.implementation!!.registerCount - 1
    if (register > 15) nmcRefuse("the player factory's int register v$register")
    return factory to register
}

private fun Instruction.nmcWrites(register: Int): Boolean {
    if (!opcode.setsRegister() || this !is OneRegisterInstruction) return false
    return registerA == register || (opcode.setsWideRegister() && registerA + 1 == register)
}

/** A viewer screen builds a component with the literal 30000 as its clip length; the Note it shows is read a few instructions earlier. */
private fun Method.nmcViewerSites(code: List<Instruction>): List<NmcSite> {
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val load = code[at]
        if (load.opcode != Opcode.CONST_WIDE_16 || (load as WideLiteralInstruction).wideLiteral != NMC_STOCK_MS) return@mapNotNull null
        val low = (load as OneRegisterInstruction).registerA
        val window = (at + 1..minOf(at + 14, code.lastIndex)).toList()
        val built = window.firstOrNull { code[it].opcode == Opcode.NEW_INSTANCE } ?: return@mapNotNull null
        val builtType = (code[built] as ReferenceInstruction).reference.toString()
        val putAt = window.firstOrNull { index ->
            val field = code[index].nmcField()
            code[index].opcode == Opcode.IPUT_WIDE && field?.definingClass == builtType && field.type == "J" &&
                (code[index] as OneRegisterInstruction).registerA == low
        } ?: return@mapNotNull null
        if (low > 254 || putAt in targets) return@mapNotNull null
        if ((at + 1 until putAt).any { code[it].nmcWrites(low) || code[it].nmcWrites(low + 1) }) return@mapNotNull null
        val readAt = (at - 1 downTo maxOf(0, at - 60)).firstOrNull { code[it].nmcField()?.definingClass == NMC_NOTE } ?: return@mapNotNull null
        if (readAt in targets) return@mapNotNull null
        NmcSite(this, putAt, low, wide = true)
    }
}

/** The note screen's own stop timer: Timer.schedule(task, 30000) with the task built from the screen. Returns the screen's type too. */
private fun Method.nmcStopSites(code: List<Instruction>): List<Pair<NmcSite, String>> {
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val call = code[at]
        val ref = call.nmcMethod()
        if (call.opcode != Opcode.INVOKE_VIRTUAL || ref == null || ref.definingClass != NMC_TIMER || ref.name != "schedule" ||
            ref.parameterTypes.map { it.toString() } != listOf("Ljava/util/TimerTask;", "J")
        ) return@mapNotNull null
        val args = call as FiveRegisterInstruction
        val load = code.getOrNull(at - 1) ?: return@mapNotNull null
        if (load.opcode != Opcode.CONST_WIDE_16 || (load as WideLiteralInstruction).wideLiteral != NMC_STOCK_MS) return@mapNotNull null
        val low = (load as OneRegisterInstruction).registerA
        if (args.registerE != low || at in targets || low > 254) return@mapNotNull null
        val init = (at - 2 downTo maxOf(0, at - 8)).firstOrNull {
            val made = code[it].nmcMethod()
            code[it].opcode == Opcode.INVOKE_DIRECT && made?.name == "<init>" && made.parameterTypes.size == 1 &&
                (code[it] as FiveRegisterInstruction).registerC == args.registerD
        } ?: return@mapNotNull null
        NmcSite(this, at, low, wide = true) to code[init].nmcMethod()!!.parameterTypes[0].toString()
    }
}

/** The note screen's progress ring: a literal 30000 stored as an int into a new button that also holds a Function0 and a flag. */
private fun Method.nmcRingSites(code: List<Instruction>): List<NmcSite> {
    if (name != "render" || code.none { it.nmcField()?.let { f -> f.definingClass == definingClass && f.type == NMC_NOTE } == true }) {
        return emptyList()
    }
    val targets by lazy { jumpTargets() }
    return code.indices.mapNotNull { at ->
        val load = code[at]
        if (load.opcode != Opcode.CONST_16 || (load as NarrowLiteralInstruction).narrowLiteral != NMC_STOCK_MS.toInt()) return@mapNotNull null
        val value = (load as OneRegisterInstruction).registerA
        val window = at + 1..minOf(at + 10, code.lastIndex)
        val built = window.firstOrNull { code[it].opcode == Opcode.NEW_INSTANCE } ?: return@mapNotNull null
        val type = (code[built] as ReferenceInstruction).reference.toString()
        val puts = (built + 1..minOf(built + 12, code.lastIndex)).filter { code[it].nmcField()?.definingClass == type }
        val putAt = puts.firstOrNull {
            code[it].opcode == Opcode.IPUT && code[it].nmcField()?.type == "I" && (code[it] as TwoRegisterInstruction).registerA == value
        } ?: return@mapNotNull null
        val callback = (putAt + 1..minOf(putAt + 8, code.lastIndex)).any { code[it].nmcField()?.type == NMC_FUNCTION0 }
        if (!callback || puts.none { code[it].opcode == Opcode.IPUT_BOOLEAN }) return@mapNotNull null
        if (value > 255 || putAt in targets || (at + 1 until putAt).any { code[it].nmcWrites(value) }) return@mapNotNull null
        NmcSite(this, putAt, value, wide = false)
    }
}

/** The viewer, ring and stop-timer sites of every Notes screen: one ring, that screen's one stop timer, and at least one viewer. */
private fun nmcViewerPlan(classes: Iterable<ClassDef>): List<NmcSite> {
    val viewers = mutableListOf<NmcSite>()
    val rings = mutableListOf<NmcSite>()
    val stops = mutableListOf<Pair<NmcSite, String>>()
    for (cls in classes) for (method in cls.methods) {
        val code = method.implementation?.instructions?.toList() ?: continue
        if (code.none { (it.opcode == Opcode.CONST_WIDE_16 && (it as WideLiteralInstruction).wideLiteral == NMC_STOCK_MS) ||
                (it.opcode == Opcode.CONST_16 && (it as NarrowLiteralInstruction).narrowLiteral == NMC_STOCK_MS.toInt()) }
        ) continue
        viewers += method.nmcViewerSites(code)
        rings += method.nmcRingSites(code)
        stops += method.nmcStopSites(code)
    }
    if (rings.size != 1) throw PatchException("Note music clip: expected 1 note screen ring, found ${rings.size}")
    val screen = rings.single().method.definingClass
    val ownStops = stops.filter { it.second == screen }.map { it.first }
    if (ownStops.size != 1) throw PatchException("Note music clip: expected 1 note screen stop timer, found ${ownStops.size}")
    if (viewers.isEmpty()) throw PatchException("Note music clip: found no note viewer clip length")
    return viewers + rings + ownStops
}

/** Everything the two edits need, or a PatchException. Reads only. */
internal fun resolveNoteMusicClip(classes: Iterable<ClassDef>): NoteMusicClipPlan {
    val editor = classes.filter { it.type == NMC_EDITOR }.singleOrNull() ?: nmcRefuse("the Notes clip editor class")
    val onCreates = editor.methods.filter {
        it.name == "onCreate" && it.nmcParameters() == listOf(NMC_BUNDLE) && it.returnType == "V" && !it.nmcIsStatic() && it.implementation != null
    }
    if (onCreates.size != 1) nmcRefuse("the editor's onCreate")
    val onCreate = onCreates.single()
    val registers = onCreate.implementation!!.registerCount
    // this and the Bundle take the last two registers; v0 has to be a plain local for the hook's string
    if (registers < 3 || registers - 2 > 15) nmcRefuse("the editor's onCreate registers")
    val code = onCreate.nmcCode()
    val duration = nmcDurationField(editor, onCreate, code, registers - 2)
    val (music, start, returnAt) = nmcEditorFields(onCreate, code, duration)
    val length = nmcLengthField(classes)
    val (player, register) = nmcPlayer(classes)
    return NoteMusicClipPlan(onCreate, returnAt, listOf(duration, music, length, start).joinToString("|"), player, register, nmcViewerPlan(classes))
}

private fun MutableMethod.injectNoteMusicEditor(plan: NoteMusicClipPlan) {
    addInstructions(
        plan.returnAt,
        """
            const-string v0, "${plan.layout}"
            invoke-static {p0, v0}, $NMC_EXTENSION->editorOpened(Ljava/lang/Object;Ljava/lang/String;)V
        """,
    )
}

private fun MutableMethod.injectNoteMusicPlayer(plan: NoteMusicClipPlan) {
    addInstructions(
        0,
        """
            invoke-static {p6}, $NMC_EXTENSION->playMs(I)I
            move-result p6
        """,
    )
}

private fun MutableMethod.injectNoteMusicLength(site: NmcSite) {
    val end = if (site.wide) site.register + 1 else site.register
    val call = if (site.wide) "playMsLong(J)J" else "playMs(I)I"
    val move = if (site.wide) "move-result-wide" else "move-result"
    addInstructions(
        site.at,
        """
            invoke-static/range {v${site.register} .. v$end}, $NMC_EXTENSION->$call
            $move v${site.register}
        """,
    )
}

private var noteMusicClipApplied = false

private val noteMusicClipResources = patch(description = "Record HushMessenger capability: $NOTE_MUSIC_CLIP") {
    dependsOn(settingsResources)
    execute {
        noteMusicClipApplied = false
        document("AndroidManifest.xml").use { it.requireFeatureAbsent(NOTE_MUSIC_CLIP) }
    }
    finalize {
        if (noteMusicClipApplied) document("AndroidManifest.xml").use { it.addFeature(NOTE_MUSIC_CLIP) }
    }
}

@Suppress("unused")
val noteMusicClipPatch = patch(
    name = "Note music clip length",
    description = "Lets the clip of a Notes song be 30, 60 or 90 seconds or the full song, by the length you pick in " +
        "HushMessenger settings. The editor opens at that length and every Notes song plays that long. " +
        "Messenger only sends where in the song the clip starts, so other people's Messenger may still play 30 seconds. " +
        "Starts off. Turn it on in HushMessenger settings > Controls.",
    default = true,
) {
    category("Inbox")
    compatibleWith(MessengerTarget.COMPATIBILITY)
    dependsOn(settingsExtension, noteMusicClipResources)
    execute {
        val plan = resolveNoteMusicClip(messengerClasses())
        val editor = mutableClassDefBy(NMC_EDITOR).methods.single { it.hookId() == plan.onCreate.hookId() }
        val player = mutableClassDefBy(NMC_PLAYER).methods.single { it.hookId() == plan.player.hookId() }
        editor.injectNoteMusicEditor(plan)
        player.injectNoteMusicPlayer(plan)
        // Highest index first, so an insert never moves one still to come in the same method.
        plan.sites.groupBy { it.method.hookId() }.forEach { (id, sites) ->
            val method = mutableClassDefBy(sites.first().method.definingClass).methods.single { it.hookId() == id }
            sites.sortedByDescending { it.at }.forEach { method.injectNoteMusicLength(it) }
        }
        noteMusicClipApplied = true
    }
}
