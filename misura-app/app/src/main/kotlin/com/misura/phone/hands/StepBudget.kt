package com.misura.phone.hands

/**
 * Steps for one hand run: it goes on while it makes progress. [patience] steps since the last thing was recorded or noted (or since the
 * start), never more than [ceiling] in all. A run that records nothing (open a setting, send a message) still stops at [patience];
 * a shopping run still finding things gets more (owner, 11 Dec: a slower run with a better result beats a fast one).
 */
class StepBudget(val patience: Int, val ceiling: Int) {
    private var since = 0; private var had = 0
    /** Called once per step [n] (from 0) with how many things are recorded or noted so far; false = out of steps. */
    fun step(n: Int, things: Int): Boolean {
        if (things > had) { had = things; since = n }
        return n < ceiling && n - since < patience
    }
    /** Why a run that used up its steps stopped, for the hand's error line. [n] = steps taken. */
    fun out(n: Int, repeats: Int) = (if (had == 0 || n >= ceiling) "didn't finish in $n steps" else "didn't finish: nothing new in the last $patience steps") +
        if (repeats >= 2) ": kept repeating the same taps ($repeats repeats)" else ""
    /** Steps left, as the hand is told. */
    fun left(n: Int) = minOf(ceiling - n, patience - (n - since))
}
