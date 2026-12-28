package dev.skomlach.biometric.behavior.credential

// Run against the same credential algorithm as the Android library. Prefixes are proxies,
// not digit-keypad captures. Keep all invalid probes and all unenrolled users in the totals.
fun main(args: Array<String>) {
    val corpus = args.single()
    val rows = generateSequence(::readLine).map { line ->
        line.split(' ').map(String::toLong).also {
            require(it.size == (if (corpus == "touch") 6 else 22) && it[1] in 0L..1L)
        }
    }.toList()
    val owners = rows.map { it[0] }.distinct()
    require(owners.size > 1)
    for (channel in CredentialChannel.entries) {
        if (corpus == "touch" && channel != CredentialChannel.PIN_4) continue
        if (corpus == "meu" && channel == CredentialChannel.HARDWARE) continue
        val n = channel.digits.takeIf { it > 0 } ?: 10
        fun features(row: List<Long>) = CredentialRhythm.features(channel,
            LongArray(n) { row[it + 2] },
            if (channel == CredentialChannel.HARDWARE) LongArray(n) { row[it + 12] - row[it + 2] }
            else longArrayOf(), n)
        val enrollment = rows.filter { it[1] == 0L }.groupBy { it[0] }
        val probes = rows.filter { it[1] == 1L }.map { it[0] to features(it) }
        var ready = 0
        var genuine = 0
        var notRecognized = 0
        var other = 0
        var falseMatches = 0
        var worst = 0.0
        for (owner in owners) {
            var model = CredentialRhythm.decode(channel, null)
            val refs = enrollment.getValue(owner)
            require(refs.size == CredentialRhythm.VISITS)
            for (sample in refs.mapNotNull(::features)) model = model.add(sample)
            if (model.ready) ready++
            var attempts = 0
            var otherMatches = 0
            var self = 0
            for ((writer, probe) in probes) {
                val familiar = probe != null && model.assess(probe) == CredentialStatus.FAMILIAR
                if (writer == owner) {
                    self++
                    genuine++
                    if (!familiar) notRecognized++
                } else {
                    attempts++
                    if (familiar) otherMatches++
                }
            }
            require(self > 0 && attempts > 0)
            worst = maxOf(worst, otherMatches.toDouble() / attempts)
            other += attempts
            falseMatches += otherMatches
        }
        println("$corpus $channel ready=$ready/${owners.size} genuineNotRecognized=$notRecognized/$genuine " +
            "otherRecognized=$falseMatches/$other maxOwnerOtherRecognized=$worst")
    }
}
