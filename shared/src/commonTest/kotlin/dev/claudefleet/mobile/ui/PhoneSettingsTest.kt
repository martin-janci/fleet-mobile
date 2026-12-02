package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.notify.NotifyKind
import dev.claudefleet.mobile.notify.PhoneQuiet
import dev.claudefleet.mobile.notify.phoneQuiet
import dev.claudefleet.mobile.notify.notifyKinds
import dev.claudefleet.mobile.store.FakePrefs
import dev.claudefleet.mobile.ui.theme.LocalClock
import dev.claudefleet.mobile.ui.theme.OrbitAccent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneSettingsTest {

    @Test
    fun the_theme_follows_the_sun_until_one_is_picked_and_survives_a_restart() {
        val prefs = FakePrefs()
        val first = PhoneSettings(prefs)
        assertEquals(ThemeChoice.SUN, first.theme.value)
        val noon = { LocalClock(dayOfYear = 290, hour = 12, minute = 30, utcOffsetHours = 2.0, standardOffsetHours = 1.0) }
        val midnight = { LocalClock(dayOfYear = 290, hour = 0, minute = 30, utcOffsetHours = 2.0, standardOffsetHours = 1.0) }
        assertFalse(ThemeChoice.SUN.isDark(systemDark = true, clock = noon))
        assertTrue(ThemeChoice.SUN.isDark(systemDark = false, clock = midnight))
        assertTrue(ThemeChoice.SYSTEM.isDark(systemDark = true))
        assertFalse(ThemeChoice.SYSTEM.isDark(systemDark = false))

        first.setTheme(ThemeChoice.LIGHT)
        assertEquals(ThemeChoice.LIGHT, first.theme.value)

        val again = PhoneSettings(prefs)
        assertEquals(ThemeChoice.LIGHT, again.theme.value, "read back from the device's store")
        assertFalse(again.theme.value.isDark(systemDark = true))
    }

    @Test
    fun an_unreadable_theme_falls_back_to_the_sun() {
        val prefs = FakePrefs().apply { putStringList("phone.theme", listOf("sepia")) }
        assertEquals(ThemeChoice.SUN, PhoneSettings(prefs).theme.value)
    }

    @Test
    fun contrast_and_accent_start_on_standard_and_cyan_and_survive_a_restart() {
        val prefs = FakePrefs()
        val first = PhoneSettings(prefs)
        assertEquals(ContrastChoice.STANDARD, first.contrast.value)
        assertEquals(OrbitAccent.CYAN, first.accent.value)
        first.setContrast(ContrastChoice.HIGH)
        first.setAccent(OrbitAccent.COPPER)
        val again = PhoneSettings(prefs)
        assertEquals(ContrastChoice.HIGH, again.contrast.value)
        assertEquals(OrbitAccent.COPPER, again.accent.value)
    }

    /** r11: Motion follows the system until one is picked, survives a restart, and maps to LocalReducedMotion. */
    @Test
    fun motion_follows_the_system_until_one_is_picked_and_survives_a_restart() {
        val prefs = FakePrefs()
        val first = PhoneSettings(prefs)
        assertEquals(MotionChoice.SYSTEM, first.motion.value)
        assertEquals(null, MotionChoice.SYSTEM.reduced)
        assertEquals(false, MotionChoice.FULL.reduced)
        assertEquals(true, MotionChoice.REDUCED.reduced)

        first.setMotion(MotionChoice.REDUCED)
        assertEquals(MotionChoice.REDUCED, PhoneSettings(prefs).motion.value, "read back from the device's store")

        prefs.putStringList("phone.motion", listOf("wobbly"))
        assertEquals(MotionChoice.SYSTEM, PhoneSettings(prefs).motion.value)
    }

    /** 14.11: the lock is kept on the device; turning it on counts as this run's unlock, a new start asks again. */
    @Test
    fun the_lock_survives_a_restart_and_is_asked_again_there() {
        val prefs = FakePrefs()
        val first = PhoneSettings(prefs)
        assertFalse(first.lock.value)
        assertFalse(first.unlocked.value)

        first.setLock(true)
        assertTrue(first.lock.value)
        assertTrue(first.unlocked.value, "the check that turned it on was this run's unlock")

        val again = PhoneSettings(prefs)
        assertTrue(again.lock.value, "read back from the device's store")
        assertFalse(again.unlocked.value, "a new start asks again")
        assertTrue(lockShown(again.lock.value, again.unlocked.value, available = true))
        again.unlock()
        assertFalse(lockShown(again.lock.value, again.unlocked.value, available = true))

        again.setLock(false)
        assertFalse(PhoneSettings(prefs).lock.value)
    }

    @Test
    fun a_phone_that_cannot_ask_is_never_locked_out() {
        assertFalse(lockShown(lockOn = true, unlocked = false, available = false))
        assertFalse(lockShown(lockOn = false, unlocked = false, available = true))
        assertTrue(answerAsksFirst(lockOn = true, available = true))
        assertFalse(answerAsksFirst(lockOn = true, available = false))
    }

    @Test
    fun an_answer_waits_for_the_check_only_while_the_lock_is_on() {
        val gate = object : BiometricGate {
            var passes = false
            val asked = mutableListOf<String>()
            override val available = true
            override fun ask(reason: String, onResult: (Boolean) -> Unit) {
                asked += reason
                onResult(passes)
            }
        }
        var sent = 0
        gate.guard(lockOn = false, reason = "Answer") { sent++ }
        assertEquals(1, sent)
        assertTrue(gate.asked.isEmpty(), "no lock, no question")

        gate.guard(lockOn = true, reason = "Answer") { sent++ }
        assertEquals(1, sent, "a failed check sends nothing")
        gate.passes = true
        gate.guard(lockOn = true, reason = "Answer") { sent++ }
        assertEquals(2, sent)
        assertEquals(listOf("Answer", "Answer"), gate.asked)
    }

    @Test
    fun this_phones_row_names_the_lock_where_the_phone_has_one() {
        assertEquals("Notifications, quiet hours, theme", thisPhoneLine(updates = false, lock = false))
        assertEquals("Notifications, quiet hours, theme, updates, lock", thisPhoneLine(updates = true, lock = true))
    }

    @Test
    fun quiet_hours_on_this_phone_say_what_they_hold_back_and_reach_the_service() {
        assertEquals("Off. The fleet's own quiet hours still apply.", quietLine(PhoneQuiet()))
        assertEquals("22:00 – 07:00 · nothing comes through", quietLine(PhoneQuiet(PhoneQuiet.NIGHT)))
        // Review w41-7: an end is kept when the field is left, not per
        // keystroke, and one equal to the other end is marked, not dropped.
        val (from, until) = PhoneQuiet.NIGHT
        assertEquals(23 * 60, clockFieldCommit("23:00", from, until))
        assertNull(clockFieldCommit("22:00", from, until), "unchanged: nothing to save")
        assertNull(clockFieldCommit("2:", from, until), "half typed")
        assertNull(clockFieldCommit("07:00", from, until), "the other end")
        assertEquals("Start and end are the same", clockFieldError("07:00", until))
        assertEquals("Start and end are the same", clockFieldError("7:00", until))
        assertNull(clockFieldError("23:00", until))
        assertEquals("A time, like 22:00", clockFieldError("032:00", until))
        assertEquals("22:00 – 07:00 · Needs you still comes through", quietLine(PhoneQuiet(PhoneQuiet.NIGHT, needsYouThrough = true)))
        val prefs = FakePrefs()
        val phone = PhoneSettings(prefs)
        phone.setQuiet(PhoneQuiet(PhoneQuiet.NIGHT, needsYouThrough = true))
        assertEquals(PhoneQuiet(PhoneQuiet.NIGHT, needsYouThrough = true), phone.quiet.value)
        assertEquals(phone.quiet.value, prefs.phoneQuiet())
    }

    @Test
    fun a_notification_switch_is_written_where_the_service_reads_it() {
        val prefs = FakePrefs()
        val phone = PhoneSettings(prefs)

        phone.setNotify(NotifyKind.FAILED, on = false)

        assertFalse(phone.notifyKinds.value.allows(NotifyKind.FAILED))
        assertFalse(prefs.notifyKinds().allows("failed"), "the Android service reads Prefs, not this object")
        assertTrue(prefs.notifyKinds().allows("waiting"))
    }
}
