package app.hushmessenger.patches.controls

import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import com.android.tools.smali.dexlib2.AccessFlags
import kotlin.test.Test
import kotlin.test.assertEquals

private const val NL_HOST = "Lcom/facebook/presence/note/music/snippeteditor/MusicNotesSnippetEditorFragment;"
private const val NL_PARAMS = "LX/2lG;LX/8eU;Lcom/facebook/presence/note/music/lyrics/LyricsEntry;Lcom/facebook/presence/note/music/musicpicker/model/MusicData;Ljava/lang/Integer;Ljava/lang/Long;Lkotlin/jvm/functions/Function0;Lkotlin/jvm/functions/Function3;JZZ"
internal const val SYNTHETIC_NOTE_LYRICS = "$NL_HOST->A03($NL_PARAMS)$NL_HOST"

private const val NL_STATIC_FINAL = 0x8 or 0x10 or 0x1

/** The factory as the stock build writes it: 17 registers, 12 of them parameters, the lyrics boolean in p10 (v15). */
private fun nlBody(key: String = "arg_can_select_lyrics", value: String = "p10") = """
    invoke-static {p4}, LX/csz;->A0d(Ljava/lang/Object;)V
    new-instance v3, $NL_HOST
    invoke-direct {v3}, $NL_HOST-><init>()V
    new-instance v2, Landroid/os/Bundle;
    invoke-direct {v2}, Landroid/os/Bundle;-><init>()V
    const-string v0, "$key"
    invoke-virtual {v2, v0, $value}, Landroid/os/BaseBundle;->putBoolean(Ljava/lang/String;Z)V
    return-object v3
""".trimIndent()

private fun nlFactory(body: String = nlBody(), flags: Int = NL_STATIC_FINAL, id: String = SYNTHETIC_NOTE_LYRICS) =
    fixtureClass(NL_HOST, listOf(fixtureMethod(id, body, 17, flags)))

/** The hook as the stock build writes it. */
internal fun noteLyricsFixture(): List<MutableClass> = listOf(nlFactory())

class NoteLyricsTest {
    private fun ids(classes: List<MutableClass>) = mirroredControls(classes).getValue(NOTE_LYRICS).map { it.hookId() }.toSet()

    @Test fun theFinderAndItsMirrorTakeTheStockFactory() {
        assertEquals(setOf(SYNTHETIC_NOTE_LYRICS), ids(noteLyricsFixture()))
    }

    @Test fun aFactoryThatIsNotStaticIsNotTheHook() {
        assertEquals(emptySet(), ids(listOf(nlFactory(flags = AccessFlags.PUBLIC.value))))
    }

    @Test fun aFactoryWithAnotherKeyIsNotTheHook() {
        assertEquals(emptySet(), ids(listOf(nlFactory(nlBody(key = "arg_edit_mode")))))
    }

    @Test fun aFactoryThatFilesAnotherParameterIsNotTheHook() {
        assertEquals(emptySet(), ids(listOf(nlFactory(nlBody(value = "p11")))))
    }

    @Test fun twoFactoriesRefuseTheControl() {
        val other = fixtureClass("LX/OtherEditor;", listOf(fixtureMethod("LX/OtherEditor;->A03($NL_PARAMS)$NL_HOST", nlBody(), 17, NL_STATIC_FINAL)))
        assertEquals(emptySet(), ids(noteLyricsFixture() + other))
    }
}
