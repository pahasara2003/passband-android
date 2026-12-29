package com.example.bandscope

import com.example.bandscope.dsp.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenModeTest {
    @Test fun morseOpensInCwAndVoiceInNfm() {
        assertEquals(Mode.CW, listenMode("CW"))
        assertEquals(Mode.USB, listenMode("USB / CW"))
        assertEquals(Mode.USB, listenMode("BPSK 1200 bd (USB)"))
        assertEquals(Mode.NFM, listenMode("NFM / BPSK 9600 bd"))
        assertEquals(Mode.NFM, listenMode("AFSK 1200 bd"))
    }
}
