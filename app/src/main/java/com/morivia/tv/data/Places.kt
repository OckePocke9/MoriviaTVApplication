package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A page about someone or some company behind titles. */
sealed interface EntityPage {
    data class Person(val id: Int, val name: String) : EntityPage
    data class Company(val id: Int, val name: String, val network: Boolean) : EntityPage
}

/**
 * The way through title and entity pages, so Back returns the way you came.
 * Each visit has its own number: a page returned to keeps its place, a page opened anew starts at the top.
 */
class Trail(private val detail: DetailModel) {
    private data class Step(val title: MetaPreview?, val entity: EntityPage?, val visit: Int)

    var entity by mutableStateOf<EntityPage?>(null)
        private set
    var visit by mutableIntStateOf(0)
        private set
    private var visits = 0
    private val steps = ArrayList<Step>()

    private val outside: Boolean get() = detail.item == null && entity == null

    private fun leaving() {
        if (outside) steps.clear() else steps.add(Step(detail.item, entity, visit))
        visit = ++visits
    }

    fun openTitle(title: MetaPreview) {
        leaving()
        entity = null
        detail.open(title)
    }

    fun openEntity(page: EntityPage) {
        leaving()
        detail.close()
        entity = page
    }

    fun back() {
        val step = steps.removeLastOrNull()
        entity = step?.entity
        visit = step?.visit ?: ++visits
        val title = step?.title
        if (title != null) detail.open(title) else detail.close()
    }

    fun clear() {
        steps.clear()
        entity = null
        detail.close()
    }
}
