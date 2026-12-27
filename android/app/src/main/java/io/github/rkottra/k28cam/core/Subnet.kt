package io.github.rkottra.k28cam.core

import java.net.InetAddress

/** Igaz, ha a [host] közvetlenül elérhető a megadott saját című hálózaton. */
fun sameSubnet(own: InetAddress, prefixLength: Int, host: InetAddress): Boolean {
    val a = own.address
    val b = host.address
    if (a.size != b.size || prefixLength !in 1..a.size * 8) return false
    return (0 until prefixLength).all { bit ->
        val mask = 0x80 shr (bit % 8)
        (a[bit / 8].toInt() and mask) == (b[bit / 8].toInt() and mask)
    }
}
