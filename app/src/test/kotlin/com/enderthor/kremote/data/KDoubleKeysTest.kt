package com.enderthor.kremote.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KDoubleKeysTest {
    @Test fun `every key does exactly one thing`() {
        KarooKey.entries.forEach { assertTrue(it.name, (it.action == null) != (it.kdoubleAction == null)) }
    }

    @Test fun `KDouble actions are its public names and its package is visible`() {
        assertEquals(
            listOf("com.enderthor.kCustomField.CAROUSEL_ONE_NEXT", "com.enderthor.kCustomField.CAROUSEL_TWO_NEXT"),
            KarooKey.entries.mapNotNull { it.kdoubleAction },
        )
        assertTrue("<package android:name=\"$KDOUBLE_PACKAGE\" />" in File("src/main/AndroidManifest.xml").readText())
    }

    @Test fun `mapping survives saving`() {
        val lc = LearnedCommand(AntRemoteKey.LAP, PressType.DOUBLE, KarooKey.KDOUBLE_CAROUSEL_TWO)
        assertEquals(lc, remoteJson.decodeFromString<LearnedCommand>(remoteJson.encodeToString(LearnedCommand.serializer(), lc)))
    }

    /** What a version without a key does with a config that has it (4.0.1 reads with these same flags). */
    @Test fun `an unknown key only unassigns its button`() {
        val json = """{"devices":[{"id":"1","name":"r","type":"ANT","learnedCommands":[
            {"command":"LAP","karooKey":"NOT_YET_INVENTED"},{"command":"MENU_DOWN","karooKey":"ZOOM_IN"}]}]}"""
        val d = remoteJson.decodeFromString<GlobalConfig>(json).devices.single()
        assertNull(d.learnedCommands[0].karooKey)
        assertEquals(KarooKey.ZOOM_IN, d.learnedCommands[1].karooKey)
    }
}
