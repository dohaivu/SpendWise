package com.spendwise.domain.usecase

import com.spendwise.data.ExpenseRepository
import com.spendwise.domain.ActiveTagToken
import com.spendwise.domain.TagParser
import com.spendwise.domain.TagUsage
import kotlinx.coroutines.flow.Flow

class ParseTagsFromNoteUseCase {
    operator fun invoke(note: String): List<String> = TagParser.parse(note)
}

class GetTagAutocompleteSuggestionsUseCase {
    /** [tags] are expected to be ordered by recent use; the first prefix matches are suggested. */
    operator fun invoke(
        token: ActiveTagToken?,
        tags: List<String>,
        limit: Int = 5
    ): List<String> {
        if (token == null) return emptyList()
        return tags
            .asSequence()
            .filter { it.startsWith(token.query, ignoreCase = true) }
            .take(limit)
            .toList()
    }
}

class GetTagUsageStatsUseCase(
    private val repository: ExpenseRepository
) {
    operator fun invoke(): Flow<List<TagUsage>> =
        repository.observeTagUsageStats()
}

class GetKnownTagsUseCase(
    private val repository: ExpenseRepository
) {
    operator fun invoke(): Flow<List<String>> =
        repository.observeTagNames()
}

