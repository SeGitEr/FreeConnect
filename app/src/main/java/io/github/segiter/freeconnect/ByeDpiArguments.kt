package io.github.segiter.freeconnect

internal object ByeDpiArguments {
    const val youtube = "-d1 -s1+s -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -a1"
    const val maxLength = 4096

    // The launcher owns the listener, file paths, and diagnostic output.
    private val values = mapOf(
        'c' to "max-conn", 'b' to "buf-size", 'u' to "cache-ttl", 'T' to "timeout",
        'A' to "auto", 'K' to "proto", 'H' to "hosts", 'V' to "pf",
        's' to "split", 'd' to "disorder", 'o' to "oob", 'q' to "disoob",
        'f' to "fake", 't' to "ttl", 'O' to "fake-offset", 'n' to "tls-sni",
        'l' to "fake-data", 'e' to "oob-data", 'M' to "mod-http", 'r' to "tlsrec",
        'a' to "udp-fake", 'g' to "def-ttl", 'w' to "delay"
    )
    private val switches = mapOf(
        'N' to "no-domain", 'X' to "no-ipv6", 'U' to "no-udp", 'F' to "tfo",
        'S' to "md5sig", 'Y' to "drop-sack", 'W' to "not-wait-send"
    )
    private val longOptions = (values + switches + ('k' to "ip-opt")).entries
        .associate { (flag, name) -> name to flag }

    fun parse(command: String): List<String> {
        require(command.length <= maxLength && '\u0000' !in command)
        val tokens = tokenize(command).let { if (it.firstOrNull() == "ciadpi") it.drop(1) else it }
        require(tokens.isNotEmpty())
        var index = 0
        while (index < tokens.size) {
            val option = tokens[index++]
            require(option.startsWith('-') && option.length > 1)
            if (option.startsWith("--")) {
                val flag = requireNotNull(longOptions[option.substring(2).substringBefore('=')])
                val attached = option.substringAfter('=', "").takeIf { '=' in option }
                when (flag) {
                    in values -> validate(flag, attached ?: tokens.getOrNull(index++))
                    'k' -> if (attached != null) validate(flag, attached)
                    else -> require(attached == null)
                }
            } else {
                for (offset in 1 until option.length) {
                    val flag = option[offset]
                    val attached = option.substring(offset + 1).takeIf { it.isNotEmpty() }
                    when (flag) {
                        in values -> {
                            validate(flag, attached ?: tokens.getOrNull(index++))
                            break
                        }
                        'k' -> {
                            if (attached != null) validate(flag, attached)
                            break
                        }
                        else -> require(flag in switches)
                    }
                }
            }
        }
        return tokens
    }

    private fun validate(flag: Char, value: String?) {
        require(!value.isNullOrEmpty())
        when (flag) {
            'H', 'l', 'k' -> require(value.startsWith(':')) // Inline values, no device file access.
            'a' -> require(value.toIntOrNull() in 0..8)
            'b' -> require(value.toIntOrNull() in 1024..65536)
            'c' -> require(value.toIntOrNull() in 1..512)
        }
    }

    private fun tokenize(command: String): List<String> {
        val tokens = mutableListOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var started = false
        var index = 0
        while (index < command.length) {
            val character = command[index++]
            when {
                character == quote -> quote = null
                character in "'\"" && quote == null -> {
                    started = true
                    quote = character
                }
                character == '\\' && quote != '\'' && index < command.length &&
                    (command[index].isWhitespace() || command[index] in "'\"\\") -> {
                    started = true
                    token.append(command[index++])
                }
                character.isWhitespace() && quote == null -> {
                    if (started) tokens.add(token.toString())
                    token.clear()
                    started = false
                }
                else -> {
                    started = true
                    token.append(character)
                }
            }
        }
        require(quote == null)
        if (started) tokens.add(token.toString())
        return tokens
    }
}
