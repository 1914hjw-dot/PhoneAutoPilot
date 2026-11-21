package com.phoneautopilot.core.a11y

import com.phoneautopilot.core.model.SelectorCandidate
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.core.model.UiTree

/**
 * Pure snapshot selector resolver supporting versioned candidate strategies for both live
 * Accessibility trees and serialized UI tree fixtures.
 */
object SelectorMatcher {

    data class MatchResult(
        val node: UiNodeSnapshot,
        val candidateIndex: Int,
    )

    fun findFirst(
        tree: UiTree,
        candidates: List<SelectorCandidate>,
        preferredOrder: List<Int> = emptyList(),
    ): MatchResult? {
        val root = tree.root ?: return null
        val orderedIndices = buildOrderedIndices(candidates.size, preferredOrder)
        for (idx in orderedIndices) {
            val candidate = candidates[idx]
            val found = findNodeDfs(root) { matches(it, candidate) }
            if (found != null) return MatchResult(found, idx)
        }
        return null
    }

    fun findAll(tree: UiTree, candidates: List<SelectorCandidate>): List<UiNodeSnapshot> {
        val root = tree.root ?: return emptyList()
        val out = mutableListOf<UiNodeSnapshot>()
        for (candidate in candidates) {
            collectNodesDfs(root, out) { matches(it, candidate) }
            if (out.isNotEmpty()) break
        }
        return out
    }

    fun findAllByPredicate(tree: UiTree, predicate: (UiNodeSnapshot) -> Boolean): List<UiNodeSnapshot> {
        val root = tree.root ?: return emptyList()
        val out = mutableListOf<UiNodeSnapshot>()
        collectNodesDfs(root, out, predicate)
        return out
    }

    fun matches(node: UiNodeSnapshot, candidate: SelectorCandidate): Boolean {
        // Security invariant (§11.2): never match or inspect password input fields.
        if (node.password) return false
        return when (candidate.by) {
            "viewId" -> node.viewId == candidate.value
            "contentDesc" -> node.contentDesc == candidate.value
            "contentDescContains" -> node.contentDesc?.contains(candidate.value) == true
            "text" -> node.text == candidate.value
            "textContains" -> node.text?.contains(candidate.value) == true
            "hint" -> node.hint == candidate.value
            "className+editable" -> node.className == candidate.value && node.editable
            "className+scrollable" -> node.className == candidate.value && node.scrollable
            else -> false
        }
    }

    private fun buildOrderedIndices(size: Int, preferred: List<Int>): List<Int> {
        val validPreferred = preferred.filter { it in 0 until size }
        val remaining = (0 until size).filter { it !in validPreferred }
        return validPreferred + remaining
    }

    private fun findNodeDfs(node: UiNodeSnapshot, predicate: (UiNodeSnapshot) -> Boolean): UiNodeSnapshot? {
        if (predicate(node)) return node
        for (child in node.children) {
            val hit = findNodeDfs(child, predicate)
            if (hit != null) return hit
        }
        return null
    }

    private fun collectNodesDfs(
        node: UiNodeSnapshot,
        out: MutableList<UiNodeSnapshot>,
        predicate: (UiNodeSnapshot) -> Boolean,
    ) {
        if (predicate(node)) out += node
        for (child in node.children) {
            collectNodesDfs(child, out, predicate)
        }
    }
}
