package dev.skomlach.biometric.compat.utils.hardware

import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.utils.hardware.BiometricPromptHardware.BiometricLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricLexiconTest {
    private val face = BiometricType.BIOMETRIC_FACE

    @Test fun normalizedDefaultsKeepScoresAndModalityBoundaries() {
        val text = "  FÁCE—ID / Обличчя & 顔認証 "
        val match = BiometricLexicon.match(text, face)
        assertEquals("face id обличчя and 顔認証", match.normalizedSource)
        assertEquals(setOf("face", "face id", "обличчя", "облич", "顔", "顔認証"), match.matchedTokens)
        assertEquals(9, match.score)
        assertFalse(BiometricLexicon.match(text, BiometricType.BIOMETRIC_IRIS).matched)
        assertEquals(match, BiometricLexicon.match(text, face))
    }

    @Test fun customTokensAndDisabledAliasesDoNotAffectLaterDefaultMatches() {
        val custom = BiometricLexicon.Config(
            customTokens = mapOf(face to setOf("DÉMO_KEY", "demo key", " ")),
            customAliases = mapOf(face to setOf("Demo-Key")),
            enableGenericEnglishAliases = false
        )
        assertTrue(BiometricLexicon.match("FaceLock", face).matchedTokens.contains("facelock"))
        assertEquals(setOf("face"), BiometricLexicon.match("FaceLock", face, custom).matchedTokens)
        assertEquals(2, BiometricLexicon.match("Demo/Key", face, custom).score)
        assertFalse(BiometricLexicon.match("Demo/Key", face).matched)
        assertTrue(BiometricLexicon.match("FaceLock", face).matchedTokens.contains("facelock"))
    }
}
