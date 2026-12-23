package com.ezhou.sttbutton

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveryTest {
    private val plain = TargetField("app", password = false, InputType.TYPE_CLASS_TEXT)

    @Test
    fun given_a_plain_field_of_the_takes_app_when_delivering_then_the_text_is_inserted() =
        assertEquals(Delivery.INSERT, Delivery.of("hello", plain, "app"))

    @Test
    fun given_focus_moved_to_a_secret_or_numeric_field_of_the_same_app_when_delivering_then_nothing_is_typed_there() {
        val moved = listOf(
            plain.copy(password = true),
            plain.copy(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            plain.copy(inputType = InputType.TYPE_CLASS_NUMBER),
            plain.copy(inputType = InputType.TYPE_CLASS_PHONE),
        )
        for (target in moved) assertEquals(target.toString(), Delivery.NO_FIELD, Delivery.of("hello", target, "app"))
    }

    @Test
    fun given_another_app_in_front_when_delivering_then_the_text_does_not_go_to_it_unless_the_take_never_knew_its_app() {
        assertEquals(Delivery.OTHER_PACKAGE, Delivery.of("hello", plain.copy(pkg = "other"), "app"))
        assertEquals(Delivery.INSERT, Delivery.of("hello", plain.copy(pkg = "other"), null))
    }

    @Test
    fun given_no_field_or_no_words_when_delivering_then_it_says_so() {
        assertEquals(Delivery.NO_FIELD, Delivery.of("hello", null, "app"))
        assertEquals(Delivery.BLANK, Delivery.of(" ", plain, "app"))
    }
}
