package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCarLifeHostTest {
    @Test
    fun automaticSelectionPreservesOppoAndExplicitSelectionCanOverrideIt() {
        val packages = setOf("com.oplus.ocar", "com.miui.carlink", "com.baidu.carlife")
        val hosts = LocalCarLifeHost.installed(packages::contains)
        assertEquals(LocalCarLifeHost.OPPO, LocalCarLifeHost.resolve(null, hosts))
        assertEquals(LocalCarLifeHost.XIAOMI, LocalCarLifeHost.resolve(LocalCarLifeHost.XIAOMI, hosts))
    }

    @Test
    fun missingPreferredHostFallsBackAndVivoRequiresBothPackages() {
        val packages = setOf("com.vivo.carlauncher", "com.baidu.carlife")
        val hosts = LocalCarLifeHost.installed(packages::contains)
        assertEquals(LocalCarLifeHost.BAIDU_CARLIFE, LocalCarLifeHost.resolve(LocalCarLifeHost.VIVO_JOVI, hosts))
        val withVivo = LocalCarLifeHost.installed((packages + "com.baidu.carlife.vivo")::contains)
        assertEquals(LocalCarLifeHost.VIVO_JOVI, LocalCarLifeHost.resolve(null, withVivo))
        assertNull(LocalCarLifeHost.resolve(null, emptyList()))
    }
}
