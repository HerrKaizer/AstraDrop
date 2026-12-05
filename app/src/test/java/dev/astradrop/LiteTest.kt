package dev.astradrop

import org.junit.Assert.assertEquals
import org.junit.Test

/** The GPU-name rules that pick the lighter glass. */
class LiteTest {
    private fun check(name: String, weak: Boolean) = assertEquals(name, weak, Lite.isWeak(name))

    @Test fun adreno() {
        check("Adreno (TM) 840", false)  // the vivo
        check("Adreno (TM) 810", false)
        check("Adreno (TM) 750", false)
        check("Adreno (TM) 720", false)
        check("Adreno (TM) 710", false)
        check("Adreno (TM) 660", false)
        check("Adreno (TM) 644", false)
        check("Adreno (TM) 642L", false) // Snapdragon 778G
        check("Adreno (TM) 619", true)
        check("Adreno (TM) 613", true)
        check("Adreno (TM) 506", true)
    }

    @Test fun mali() {
        check("Mali-G57 MC2", true)      // Helio G99 (the Redmi)
        check("Mali-G52 MC2", true)
        check("Mali-G68 MC4", true)
        check("Mali-G76 MC4", true)
        check("Mali-G57", true)
        check("Mali-G615 MC2", false)    // Dimensity 7300
        check("Mali-G610 MC3", false)
        check("Mali-G710 MC10", false)
        check("Mali-G77 MC9", false)     // Dimensity 1200 (the Tecno)
        check("Mali-G78", false)         // Pixel 6
        check("Immortalis-G925", false)
        check("Mali-G1-Ultra MC12", false)
        check("Mali-G1-Pro MC4", false)
        check("Mali-G310", true)
        check("Mali-G510 MC2", true)
    }

    @Test fun others() {
        check("Samsung Xclipse 940", false)
        check("Samsung Xclipse 540", false)
        check("PowerVR Rogue GE8320", true)
        check("Maleoon 910", false)      // unknown: full look
        check("", false)
    }
}
