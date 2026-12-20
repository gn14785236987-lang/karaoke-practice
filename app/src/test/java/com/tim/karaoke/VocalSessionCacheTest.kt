package com.tim.karaoke

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalSessionCacheTest {
    @Test fun requiresConfirmedSessionAndActiveAccompaniment() {
        val cache = VocalSessionCache<String>()
        assertFalse(cache.canReuse("session1", true))
        cache.remember("session1")
        assertTrue(cache.canReuse("session1", true))
        assertFalse(cache.canReuse("session1", false))
        assertFalse(cache.canReuse("restarted", true))
        assertFalse(cache.canReuse(null, true))
        cache.clear()
        assertFalse(cache.canReuse("session1", true))
    }
}
