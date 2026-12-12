package app.hushmessenger.patches.controls

import app.hushmessenger.patches.MessengerTarget
import app.hushmessenger.patches.messengerClasses
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch

/**
 * The color of the ring around your picture on a note, which Messenger's own screens don't let you set. It rides on what the
 * note-create call already carries, the presentation's "note_user_profile_style". Names were read from the dex of
 * 588.1.0.66.98 (347617499) only, and the finder refuses unless the shape matches exactly.
 */
internal const val NOTE_RING = "note_ring"

private const val RING_EXTENSION = "Lapp/hushmessenger/extension/NoteRing;"

private var noteRingApplied = false

private val noteRingResources = patch(description = "Record HushMessenger capability: $NOTE_RING") {
    dependsOn(settingsResources)
    execute {
        noteRingApplied = false
        document("AndroidManifest.xml").use { it.requireFeatureAbsent(NOTE_RING) }
    }
    finalize { if (noteRingApplied) document("AndroidManifest.xml").use { it.addFeature(NOTE_RING) } }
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
