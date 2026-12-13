package dev.skomlach.common.translate

import org.junit.Assert.assertEquals
import org.junit.Test

class CompleteTranslationTest {
    private val message = "Register again. Confirm screen lock."

    @Test fun failedSentenceUsesFallbackWithoutLosingTheOtherInstructions() {
        val requests = mutableListOf<String>()
        val result = translateCompleteMessage(message, { if (it == "Register again") "Повторіть реєстрацію" else null }) {
            requests += it
            "Підтвердьте блокування екрана"
        }
        assertEquals(listOf("Confirm screen lock"), requests)
        assertEquals("Повторіть реєстрацію. Підтвердьте блокування екрана.", result)
    }

    @Test fun missingPartReturnsOriginalSoCallerCannotCacheATruncatedMessage() {
        for (missing in listOf("Register again", "Confirm screen lock")) {
            assertEquals(message, translateCompleteMessage(message, { if (it == missing) " " else "Переклад" }) { null })
        }
    }

    @Test fun punctuationAndSpacingArePreservedWithoutAnExtraStop() {
        assertEquals("Раз.\nДва", translateCompleteMessage("One.\nTwo",
            { if (it == "One") "Раз" else "Два" }) { error("Unexpected fallback") })
    }
}
