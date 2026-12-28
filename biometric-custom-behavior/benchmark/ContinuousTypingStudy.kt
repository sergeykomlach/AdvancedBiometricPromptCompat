package dev.skomlach.biometric.compat.engine.internal.behavior

private class Writer {
    val first = mutableListOf<DoubleArray>()
    val later = mutableListOf<DoubleArray>()
}

private class Errors {
    var rejected = 0
    var accepted = 0
    fun add(own: Boolean, match: Boolean) {
        if (own && !match) rejected++
        if (!own && match) accepted++
    }
}

/** Private pipe from continuous_typing.py. Each row is one anonymous 50-key timing block. */
fun main(args: Array<String>) {
    require(System.console() == null && args.size == 1 && args[0] in listOf("--fit", "--compare", "--within"))
    val fit = args[0] == "--fit"
    val writers = sortedMapOf<Int, Writer>()
    var invalid = 0
    System.`in`.bufferedReader().forEachLine { line ->
        val row = line.split(' ')
        val n = ContinuousTypingProfile.KEYS
        require(row.size == n * 2 + 2 && row[1] in listOf("1", "2"))
        val id = row[0].toInt()
        val writer = writers.getOrPut(id) { Writer() }
        val features = ContinuousTypingProfile.features(
            LongArray(n) { row[it + 2].toLong() }, LongArray(n) { row[it + 2 + n].toLong() })
        if (features == null) invalid++
        else if (fit) println("$id ${row[1]} ${features.joinToString(" ")}")
        else (if (row[1] == "1") writer.first else writer.later).add(features)
    }
    if (fit) return
    if (args[0] == "--within") {
        for (writer in writers.values) {
            writer.first.clear()
            writer.first.addAll(writer.later.take(ContinuousTypingProfile.ENROLL))
            writer.later.subList(0, writer.first.size).clear()
        }
    }
    val eligible = writers.filterValues {
        it.first.size >= ContinuousTypingProfile.ENROLL && it.later.size >= ContinuousTypingProfile.VERIFY
    }
    val total = Errors()
    val control = Errors()
    val commonCutoff = Errors()
    var genuine = 0
    var other = 0
    var farUp = 0
    var frrDown = 0
    var frrUp = 0
    for ((id, owner) in eligible) {
        val base = owner.first.take(ContinuousTypingProfile.ENROLL)
        val reference = DoubleArray(base.first().size) { i -> base.sumOf { it[i] / base.size } }
        val short = Errors()
        val long = Errors()
        for ((writer, data) in eligible) {
            val profile = ContinuousTypingProfile()
            val ready = base.map(profile::add)
            check(ready.last() == ContinuousTypingSignal.BASELINE_READY)
            for (block in data.later.windowed(ContinuousTypingProfile.VERIFY, ContinuousTypingProfile.VERIFY)) {
                val own = id == writer
                if (own) genuine++ else other++
                val decision = block.map(profile::add)
                check(decision.dropLast(1).all { it == null } &&
                    decision.last() in listOf(ContinuousTypingSignal.CONSISTENT, ContinuousTypingSignal.RECHECK))
                // Largest whole cutoff below the minimum development impostor distance
                // for the single-window control. The continuous rule was fixed independently.
                short.add(own, ContinuousTypingProfile.distance(reference, block.first()) < 7.0)
                commonCutoff.add(own, ContinuousTypingProfile.matches(reference, block.first()))
                long.add(own, decision.last() == ContinuousTypingSignal.CONSISTENT)
            }
        }
        if (long.accepted > short.accepted) farUp++
        if (long.rejected < short.rejected) frrDown++
        if (long.rejected > short.rejected) frrUp++
        control.accepted += short.accepted
        control.rejected += short.rejected
        total.accepted += long.accepted
        total.rejected += long.rejected
    }
    check(writers.size == 50 && eligible.size == 50 && genuine > 0 && other > 0)
    println("eligible ${eligible.size}, quality exclusions $invalid")
    println("one window at common cutoff FRR ${commonCutoff.rejected}/$genuine FAR ${commonCutoff.accepted}/$other")
    println("one window at calibrated cutoff FRR ${control.rejected}/$genuine FAR ${control.accepted}/$other")
    println("continuous FRR ${total.rejected}/$genuine FAR ${total.accepted}/$other")
    println("lower FRR $frrDown, higher FRR $frrUp, higher FAR $farUp")
    check(farUp == 0 && total.rejected < control.rejected) { "Continuous comparison did not pass" }
}
