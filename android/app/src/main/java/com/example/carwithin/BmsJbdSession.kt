package com.example.carwithin

// JBD read and module authentication from the CarWithin iOS maibms adapter (MIT).
internal class JbdBmsSession(private val password: String) : BmsReadSession {
    private var pending = 0
    private var sent = 0L
    private var command = 3
    private var authenticated = false
    private var triedLogin = false
    private var halted = false
    private var buffer = ByteArray(0)
    private var cells = emptyList<Double?>()
    private var cellsAt = -10000L
    private var model: String? = null
    var error: String? = null
        private set

    override fun request(now: Long): ByteArray? {
        if (halted) return null
        if (pending != 0) {
            if (now - sent < 3000) return null
            if (pending == 0x15) {
                rejectLogin()
                return null
            }
            if (pending == 3) tryLogin()
            else command = 3
        }
        pending = command
        sent = now
        buffer = ByteArray(0)
        if (command == 0x15) {
            val body = byteArrayOf(0x15, 6) + password.toByteArray(Charsets.US_ASCII)
            return byteArrayOf(-1, -86) + body + body.sumOf { it.toInt() }.toByte()
        }
        return byteArrayOf(-35, -91, command.toByte(), 0, -1, (-command).toByte(), 0x77)
    }

    override fun append(bytes: ByteArray, now: Long): List<BmsReading> {
        if (pending == 0 || now - sent >= 3000) return emptyList()
        buffer = (buffer + bytes).takeLast(520).toByteArray()
        while (buffer.size >= 4) {
            val d = BmsBytes(buffer)
            if (pending == 0x15 && d.u(0) == 255 && d.u(1) == 170) {
                if (d.u(2) != 0x15 || d.u(3) != 1) { discard(1); continue }
                if (buffer.size < 6) break
                if (((d.u(2) + d.u(3) + d.u(4)) and 255) != d.u(5)) { discard(1); continue }
                pending = 0
                if (d.u(4) == 0 || d.u(4) == 2) {
                    authenticated = true
                    command = 3
                } else rejectLogin()
                break
            }
            if (d.u(0) != 0xdd || d.u(1) !in listOf(3, 4, 5, 0x80, 0x83)) { discard(1); continue }
            val length = d.u(3) + 7
            if (buffer.size < length) break
            val sum = (2 until length - 3).sumOf { d.u(it) }
            if (d.u(length - 1) != 0x77 || d.be(length - 3) != (-sum and 65535)) { discard(1); continue }
            val frame = buffer.copyOf(length)
            discard(length)
            if (d.u(1) != pending && !(pending == 3 && d.u(1) in listOf(0x80, 0x83))) continue
            pending = 0
            if (d.u(2) != 0 || d.u(1) !in 3..5) {
                if (command == 3) tryLogin() else command = 3
                return emptyList()
            }
            return when (command) {
                3 -> {
                    command = 4
                    val r = ReadOnlyBms.JBD.decode(frame) ?: return emptyList()
                    listOf(r.copy(cells = cells.takeIf { now - cellsAt < 5000 }.orEmpty(),
                        details = r.details + listOfNotNull(model?.let { "型号" to it }).toMap()))
                }
                4 -> {
                    command = if (model == null) 5 else 3
                    if (d.u(3) in 2..64 && d.u(3) % 2 == 0) {
                        cells = (4 until length - 3 step 2).map { d.be(it).takeIf { raw -> raw in 500..6000 }?.div(1000.0) }
                        cellsAt = now
                    }
                    emptyList()
                }
                else -> {
                    command = 3
                    model = d.text(4, d.u(3))
                    emptyList()
                }
            }
        }
        return emptyList()
    }

    private fun discard(count: Int) { buffer = buffer.copyOfRange(count, buffer.size) }

    private fun tryLogin() {
        if (password.length == 6 && password.all { it in ' '..'~' } && !triedLogin && !authenticated) {
            triedLogin = true
            command = 0x15
        } else command = 3
    }

    private fun rejectLogin() {
        halted = true
        error = "嘉佰达登录失败，请核对设备密码"
    }
}

