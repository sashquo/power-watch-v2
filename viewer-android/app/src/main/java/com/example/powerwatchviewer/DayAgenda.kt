package com.example.powerwatchviewer

data class AgendaPeriod(val start: Long,val end: Long,val left: ChartInterval,val right: ChartInterval)
fun agendaPeriods(left: List<ChartInterval>,right: List<ChartInterval>): List<AgendaPeriod> {
    val bounds=(left+right).flatMap {listOf(it.start,it.end)}.distinct().sorted()
    return bounds.zipWithNext().mapNotNull {(a,b)->
        val l=left.find {a>=it.start&&a<it.end};val r=right.find {a>=it.start&&a<it.end}
        if(l==null||r==null||a==b)null else AgendaPeriod(a,b,l,r)
    }
}
