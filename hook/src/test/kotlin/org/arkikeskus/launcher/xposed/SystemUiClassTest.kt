package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The class table is what an Android update edits: every entry needs a name, no class may be
 * listed under two entries (a hook would then claim another's target), and a view or parameter
 * type must match any of an entry's names, the older fallback too.
 */
class SystemUiClassTest {
    @Test
    fun `every entry has a name and no name is listed twice`() {
        val all = SystemUiClass.entries.flatMap { it.names.toList() }
        assertThat(SystemUiClass.entries.all { it.names.isNotEmpty() }).isTrue()
        assertThat(all).containsNoDuplicates()
    }

    @Test
    fun `matches every name of an entry and nothing else`() {
        val snap = SystemUiClass.DIVIDER_SNAP_ALGORITHM
        assertThat(snap.names.all { snap.matches(it) }).isTrue()
        assertThat(snap.matches(SystemUiClass.STAGE_COORDINATOR.names.first())).isFalse()
        assertThat(snap.matches(null)).isFalse()
    }

    @Test
    fun `short name is the class without its package`() {
        assertThat(SystemUiClass.NOTIFICATION_STACK.shortName).isEqualTo("NotificationStackScrollLayout")
    }
}
