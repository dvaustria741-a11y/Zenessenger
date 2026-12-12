package app.hushmessenger.patches.controls

import app.hushmessenger.patches.MessengerTarget
import app.hushmessenger.patches.messengerClasses
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * Two things a note sends that Messenger's own screens don't let you set: the color of the ring around your picture, and the
 * song title and artist a music note shows. Both ride on what the note-create call already carries, which the stock
 * viewer reads back: the presentation's "note_user_profile_style" and the music fields. Names were read from the dex of
 * 588.1.0.66.98 (347617499) only, and each finder refuses unless the shape matches exactly.
 */
internal const val NOTE_RING = "note_ring"
internal const val NOTE_MUSIC_NAME = "note_music_name"

private const val RING_EXTENSION = "Lapp/hushmessenger/extension/NoteRing;"
private const val NAME_EXTENSION = "Lapp/hushmessenger/extension/NoteMusicName;"
private const val NOTE_SCREEN = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment;"
private const val MUSIC_DATA = "Lcom/facebook/presence/note/music/musicpicker/model/MusicData;"
private const val STRING = "Ljava/lang/String;"

/** Strings that only the New note screen's post tap holds together on this build: the note text's song prefix and separator, and the send's own keys. */
private val POST_TAP_STRINGS = setOf("🎵 ", " · ", "note_type", "audience_type", "creation_screen_closed")
private const val SONG_PREFIX = "🎵 "

private fun Instruction.noteField(): FieldReference? = (this as? ReferenceInstruction)?.reference as? FieldReference
private fun Instruction.noteString(): String? = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

/** The names the music-name hook reads, in the order NoteMusicName.parseLayout expects. */
internal class NoteMusicNamePlan(val method: Method, val layout: String)

private fun nameRefuse(what: String): Nothing = throw PatchException("Note music name: $what no longer matches the tested build")

private fun Method.isPostTapShape(): Boolean {
    if (AccessFlags.STATIC.isSet(accessFlags) || returnType != "V" || parameterTypes.isNotEmpty()) return false
    val code = implementation?.instructions ?: return false
    val strings = code.mapNotNull { it.noteString() }.toSet()
    return strings.containsAll(POST_TAP_STRINGS)
}

/** The register the song's title and artist land in, read off the invoke that joins them into the note text. */
private fun nameFields(code: List<Instruction>): Pair<String, String> {
    val pairs = mutableSetOf<Pair<String, String>>()
    for (at in code.indices) {
        if (code[at].noteString() != SONG_PREFIX || at < 2) continue
        val first = code[at - 2]
        val second = code[at - 1]
        val a = first.noteField()
        val b = second.noteField()
        if (first.opcode != Opcode.IGET_OBJECT || second.opcode != Opcode.IGET_OBJECT) continue
        if (a == null || b == null || a.definingClass != MUSIC_DATA || b.definingClass != MUSIC_DATA) continue
        if (a.type != STRING || b.type != STRING) continue
        // The join is "prefix", title, separator, artist: its second and fourth registers are the two loaded names.
        val join = code.drop(at).take(6).firstOrNull { it.opcode == Opcode.INVOKE_STATIC || it.opcode == Opcode.INVOKE_STATIC_RANGE }
            ?: continue
        val registers = when (join) {
            is FiveRegisterInstruction -> listOf(join.registerC, join.registerD, join.registerE, join.registerF)
            is RegisterRangeInstruction -> List(4) { join.startRegister + it }
            else -> continue
        }
        if (registers[1] != (first as OneRegisterInstruction).registerA || registers[3] != (second as OneRegisterInstruction).registerA) continue
        pairs += a.name to b.name
    }
    if (pairs.size != 1) nameRefuse("the title and artist loads (found ${pairs.size} distinct pairs)")
    return pairs.single()
}

internal fun findNoteMusicName(classes: Iterable<ClassDef>): NoteMusicNamePlan {
    val taps = classes.flatMap { cls -> cls.methods.filter { it.isPostTapShape() } }
    if (taps.size != 1) throw PatchException("Note music name: expected 1 note post tap, found ${taps.size}")
    val tap = taps.single()
    val code = tap.implementation!!.instructions.toList()
    val registers = tap.implementation!!.registerCount
    // this takes the last register, so v0 and v1 are locals nothing has written yet when the method starts
    if (registers < 3) nameRefuse("the post tap's registers")
    val screens = code.mapNotNull { it.noteField() }.filter { it.definingClass == tap.definingClass && it.type == NOTE_SCREEN }.map { it.name }.distinct()
    if (screens.size != 1) nameRefuse("the callback's New note screen field (${screens.size})")
    val songs = code.mapNotNull { it.noteField() }.filter { it.definingClass == NOTE_SCREEN && it.type == MUSIC_DATA }.map { it.name }.distinct()
    if (songs.size != 1) nameRefuse("the screen's song field (${songs.size})")
    val (title, artist) = nameFields(code)
    if (title == artist) nameRefuse("the song's name fields")
    return NoteMusicNamePlan(tap, listOf(screens.single(), songs.single(), title, artist, tap.name).joinToString("|"))
}

private var noteRingApplied = false
private var noteMusicNameApplied = false

private val noteRingResources = patch(description = "Record HushMessenger capability: $NOTE_RING") {
    dependsOn(settingsResources)
    execute {
        noteRingApplied = false
        document("AndroidManifest.xml").use { it.requireFeatureAbsent(NOTE_RING) }
    }
    finalize { if (noteRingApplied) document("AndroidManifest.xml").use { it.addFeature(NOTE_RING) } }
}

private val noteMusicNameResources = patch(description = "Record HushMessenger capability: $NOTE_MUSIC_NAME") {
    dependsOn(settingsResources)
    execute {
        noteMusicNameApplied = false
        document("AndroidManifest.xml").use { it.requireFeatureAbsent(NOTE_MUSIC_NAME) }
    }
    finalize { if (noteMusicNameApplied) document("AndroidManifest.xml").use { it.addFeature(NOTE_MUSIC_NAME) } }
}

@Suppress("unused")
val noteRingPatch = patch(
    name = "Note avatar ring",
    description = "Sets the colors of the ring around your picture on your notes. Pick two to four colors in HushMessenger settings. " +
        "Sent with the note's other look settings, so people without this patch may see it when Facebook allows it. " +
        "Starts off. Turn it on in HushMessenger settings > Controls.",
) {
    category("Inbox")
    compatibleWith(MessengerTarget.COMPATIBILITY)
    dependsOn(settingsExtension, noteRingResources)
    execute {
        val posts = messengerClasses().flatMap { cls -> cls.methods.filter { it.bubblePostSite() != null } }
        if (posts.size != 1) throw PatchException("Note avatar ring: expected 1 note send call, found ${posts.size}")
        val method = mutableClassDefBy(posts.single().definingClass).methods.single { it.hookId() == posts.single().hookId() }
        val (at, register) = method.bubblePostSite() ?: throw PatchException("Note avatar ring: the note send call moved")
        method.addInstructions(at, "invoke-static/range {v$register .. v$register}, $RING_EXTENSION->onPost(Ljava/lang/Object;)V")
        noteRingApplied = true
    }
}

@Suppress("unused")
val noteMusicNamePatch = patch(
    name = "Note music name",
    description = "Asks for the title and artist to show each time you post a music note. The song is the one you picked and plays as before. " +
        "Sent with the note, so people without this patch may see the names you typed, if Facebook keeps them. " +
        "Starts off. Turn it on in HushMessenger settings > Controls.",
) {
    category("Inbox")
    compatibleWith(MessengerTarget.COMPATIBILITY)
    dependsOn(settingsExtension, noteMusicNameResources)
    execute {
        val plan = findNoteMusicName(messengerClasses())
        val method = mutableClassDefBy(plan.method.definingClass).methods.single { it.hookId() == plan.method.hookId() }
        method.addInstructionsWithLabels(
            0,
            """
                move-object/from16 v0, p0
                const-string v1, "${plan.layout}"
                invoke-static {v0, v1}, $NAME_EXTENSION->beforePost(Ljava/lang/Object;Ljava/lang/String;)Z
                move-result v0
                if-eqz v0, :post
                return-void
            """,
            ExternalLabel("post", method.getInstruction(0)),
        )
        noteMusicNameApplied = true
    }
}
