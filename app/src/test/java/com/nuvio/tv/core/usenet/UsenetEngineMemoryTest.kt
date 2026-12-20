package com.nuvio.tv.core.usenet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsenetEngineMemoryTest {
    @Test fun `reads the resident set from a proc status file`() {
        val status = "Name:\tlibnuvio_usenet\nVmPeak:\t  912340 kB\nVmHWM:\t  160220 kB\nVmRSS:\t  149876 kB\nRssAnon:\t  131000 kB\n"
        assertEquals(149876L, UsenetSidecar.parseVmRssKb(status))
    }

    @Test fun `a status without VmRSS gives nothing`() {
        assertNull(UsenetSidecar.parseVmRssKb("Name:\tzombie\nState:\tZ (zombie)\n"))
        assertNull(UsenetSidecar.parseVmRssKb(""))
    }

    @Test fun `memory targets follow the profile`() {
        assertEquals(96, UsenetSidecar.memoryTargetMiB("low-memory"))
        assertEquals(144, UsenetSidecar.memoryTargetMiB("balanced"))
        assertEquals(224, UsenetSidecar.memoryTargetMiB("throughput"))
        assertEquals(144, UsenetSidecar.memoryTargetMiB("unknown"))
    }
}
