package com.bitchat.android.chat.session

import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ChatSessionScopeTest {
    @Test
    fun `cleanup registered before during and after clear runs exactly once`() {
        val session = ChatSessionScope.forTest(TestScope())
        val calls = mutableListOf<String>()
        session.addOnCleared {
            calls += "before"
            session.addOnCleared { calls += "during" }
            session.clear()
        }
        session.clear()
        session.addOnCleared { calls += "after" }
        session.clear()

        assertEquals(listOf("before", "during", "after"), calls)
        assertFalse(session.scope.isActive)
    }
}
