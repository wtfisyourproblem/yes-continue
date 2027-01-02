package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.ChapterAnchorUpdate
import org.ao3reader.core.data.db.ChapterEntity
import org.ao3reader.core.data.db.NoteEntity
import org.ao3reader.core.data.db.NoteRelocationUpdate
import org.ao3reader.core.model.NOTE_JUMP_STATE_CHAPTER_REMOVED
import org.ao3reader.core.model.NOTE_JUMP_STATE_CHANGED
import org.ao3reader.core.model.NOTE_JUMP_STATE_IDENTITY_UNCERTAIN
import org.ao3reader.core.model.WorkUpdateDiff

internal fun planNoteRelocations(
    oldRows: List<ChapterEntity>,
    newRows: List<ChapterEntity>,
    notes: List<NoteEntity>,
    diff: WorkUpdateDiff?,
    moveByPosition: Map<Int, Int>,
    oldVersion: Long,
): List<NoteRelocationUpdate> {
    if (newRows.isEmpty()) return emptyList()
    val oldByPos = oldRows.sortedBy { it.orderIndex }
    val identityUncertain = diff?.identityUncertain == true
    val explicitRemoved = if (identityUncertain) {
        emptySet()
    } else {
        diff?.removedChapters.orEmpty().mapNotNull { it.oldIndex }.toSet()
    }
    val newIndexById = HashMap<String, Int>(newRows.size)
    newRows.forEachIndexed { index, row ->
        row.remoteChapterId?.takeIf { it.isNotBlank() }?.let { newIndexById[it] = index }
    }
    // 历史单章恢复出的 ID 只在旧行确为无 ID 单章、且该 ID 在新版唯一存在时作为可信身份。
    val recoveredId = diff?.recoveredIdentity
        ?.takeIf { oldByPos.size == 1 && oldByPos.single().remoteChapterId.isNullOrBlank() }
        ?.remoteChapterId
    val paragraphsCache = HashMap<Int, List<String>>()

    fun paragraphs(pos: Int): List<String> = paragraphsCache.getOrPut(pos) { paragraphsOf(newRows[pos].body) }

    val updates = ArrayList<NoteRelocationUpdate>()
    notes.forEach { note ->
        val oldIndex = note.chapterIndex ?: return@forEach
        val oldRow = oldByPos.getOrNull(oldIndex) ?: return@forEach
        val originTitle = oldRow.title
        val originId = oldRow.remoteChapterId.orEmpty()

        fun update(
            targetIndex: Int?,
            paragraphIndex: Int?,
            startOffset: Int?,
            endParagraphIndex: Int?,
            endOffset: Int?,
            state: String,
        ) = NoteRelocationUpdate(
            noteId = note.id,
            chapterIndex = targetIndex,
            paragraphIndex = paragraphIndex,
            startOffset = startOffset,
            endParagraphIndex = endParagraphIndex,
            endOffset = endOffset,
            anchorState = state,
            originChapterIndex = oldIndex,
            originChapterTitle = originTitle,
            originChapterId = originId,
            originVersion = oldVersion,
        )

        fun unlocate(state: String) = update(null, null, null, null, null, state)

        val trustedId = oldRow.remoteChapterId?.takeIf { it.isNotBlank() } ?: recoveredId
        val knownNewPos = trustedId?.let { newIndexById[it] }
        if (knownNewPos != null) {
            updates += relocateKnown(note, oldRow, knownNewPos, newRows[knownNewPos], ::paragraphs, ::update)
            return@forEach
        }
        // 调用方已经根据标题 / 正文指纹建立了唯一章节映射时，优先使用该映射；
        // 即使没有远端章 ID，也不能让整章感想因为章节身份被标成不确定。
        val explicitMove = moveByPosition[oldIndex]
        if (explicitMove != null && newRows.indices.contains(explicitMove)) {
            updates += relocateKnown(note, oldRow, explicitMove, newRows[explicitMove], ::paragraphs, ::update)
            return@forEach
        }
        if (!identityUncertain) {
            val moved = moveByPosition[oldIndex]
            if (moved != null && newRows.indices.contains(moved)) {
                updates += relocateKnown(note, oldRow, moved, newRows[moved], ::paragraphs, ::update)
            } else if (oldIndex in explicitRemoved) {
                updates += unlocate(NOTE_JUMP_STATE_CHAPTER_REMOVED)
            } else if (oldRows.size == 1 && newRows.size == 1 && trustedId == null) {
                updates += relocateKnown(note, oldRow, 0, newRows[0], ::paragraphs, ::update)
            } else {
                updates += unlocate(NOTE_JUMP_STATE_IDENTITY_UNCERTAIN)
            }
            return@forEach
        }
        val alreadyLost = note.anchorState.isNotBlank() || (note.startOffset ?: 0) < 0
        val tryQuote = note.kind == "HIGHLIGHT" && note.paragraphIndex != null && !alreadyLost &&
            note.anchorLayer != "TRANSLATION" && !note.quote.isNullOrBlank()
        if (!tryQuote) {
            updates += unlocate(note.anchorState.ifBlank { NOTE_JUMP_STATE_IDENTITY_UNCERTAIN })
            return@forEach
        }
        val matches = ArrayList<Pair<Int, ChapterAnchorUpdate>>(2)
        for (pos in newRows.indices) {
            if (newRows[pos].body.isBlank()) continue
            val anchor = relocateHighlight(note, paragraphs(pos)) ?: continue
            matches += pos to anchor
            if (matches.size > 1) break
        }
        val single = matches.singleOrNull()
        if (single == null) {
            updates += unlocate(NOTE_JUMP_STATE_IDENTITY_UNCERTAIN)
        } else {
            val (pos, anchor) = single
            updates += update(
                targetIndex = pos,
                paragraphIndex = anchor.paragraphIndex,
                startOffset = anchor.startOffset,
                endParagraphIndex = anchor.endParagraphIndex,
                endOffset = anchor.endOffset,
                state = "",
            )
        }
    }
    return updates
}

/** 可靠身份下的同章迁移：章节变了跟随章号，坐标按正文是否变化决定保留 / 重定位 / 标失效。 */
private fun relocateKnown(
    note: NoteEntity,
    oldRow: ChapterEntity,
    newPos: Int,
    newRow: ChapterEntity,
    paragraphs: (Int) -> List<String>,
    update: (Int?, Int?, Int?, Int?, Int?, String) -> NoteRelocationUpdate,
): NoteRelocationUpdate {
    val alreadyLost = note.anchorState.isNotBlank() || (note.startOffset ?: 0) < 0
    val paragraph = note.paragraphIndex
    if (paragraph == null) {
        return update(newPos, null, note.startOffset, note.endParagraphIndex, note.endOffset, note.anchorState)
    }
    if (alreadyLost) {
        return update(newPos, paragraph, note.startOffset, note.endParagraphIndex, note.endOffset, note.anchorState)
    }
    val bodyUnchanged = oldRow.body.isNotBlank() && oldRow.body == newRow.body
    if (bodyUnchanged) {
        return update(newPos, paragraph, note.startOffset, note.endParagraphIndex, note.endOffset, "")
    }
    if (newRow.body.isBlank()) {
        return update(newPos, paragraph, -1, note.endParagraphIndex, -1, NOTE_JUMP_STATE_CHANGED)
    }
    if (note.anchorLayer == "TRANSLATION") {
        return update(newPos, paragraph, -1, note.endParagraphIndex, -1, NOTE_JUMP_STATE_CHANGED)
    }
    val anchor = relocateHighlight(note, paragraphs(newPos))
    return if (anchor != null) {
        update(newPos, anchor.paragraphIndex, anchor.startOffset, anchor.endParagraphIndex, anchor.endOffset, "")
    } else {
        update(newPos, paragraph, -1, note.endParagraphIndex, -1, NOTE_JUMP_STATE_CHANGED)
    }
}
