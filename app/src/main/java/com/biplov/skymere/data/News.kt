package com.biplov.skymere.data

/** What one version has to tell, under its [number]. With [fixes] alone that is a few lines on a small card. Otherwise it has a page, whose parts are in the interface. */
class News(val number: Int, val fixes: List<String> = emptyList()) {
    val page get() = fixes.isEmpty()

    companion object {
        /** Every version with something to tell, oldest first: 1.1.0, 1.2.0 and 1.3.0. A new one goes at the end. */
        val ALL = listOf(News(1), News(2), News(3))
        /** What came after number [seen]. For somebody who has seen it all that is the newest again. */
        fun since(seen: Int, all: List<News> = ALL) = all.filter { it.number > seen }.ifEmpty { all.takeLast(1) }
    }
}
