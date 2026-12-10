package com.maestroseb.marcarpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsBeaconTest {

    @Test
    fun readsAnExactPacket() {
        val p = WindowsBeacon.parse("MARCARPRO1|0123456789ABCDEF|AULA-3|on")
        assertNotNull(p)
        assertEquals("0123456789abcdef", p!!.id)
        assertEquals("AULA-3", p.name)
        assertTrue(p.on)
        assertFalse(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|off")!!.on)
    }

    @Test
    fun readsThePupilsField() {
        val p = WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|on|pupils")
        assertNotNull(p)
        assertTrue(p!!.on)
        assertTrue(p.pupils)
        assertFalse(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|on")!!.pupils)
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|on|other"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|off|pupils"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|on|pupils|x"))
    }

    @Test
    fun readsTheNewFieldAndItsNumber() {
        val p = WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|on|new")
        assertTrue(p!!.fresh)
        assertFalse(p.pupils)
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|AULA-3|off|new"))
        assertEquals((java.math.BigInteger("f87d4a1e6624c4ca", 16).mod(java.math.BigInteger("900")).toInt() + 100).toString(), WindowsBeacon.code("f87d4a1e6624c4ca"))
    }

    @Test
    fun ignoresEverythingElse() {
        assertNull(WindowsBeacon.parse(null))
        assertNull(WindowsBeacon.parse(""))
        assertNull(WindowsBeacon.parse("hola"))
        assertNull(WindowsBeacon.parse("MARCARPRO2|0123456789abcdef|PC|on"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcde|PC|on")) // 15 chars
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdeg|PC|on")) // not hex
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef||on")) // no name
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|PC|maybe"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|PC|on|extra"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|P\u0001C|on"))
        assertNull(WindowsBeacon.parse("MARCARPRO1|0123456789abcdef|${"x".repeat(41)}|on"))
    }
}
