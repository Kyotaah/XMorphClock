package com.drdisagree.xmorphclock.domain.usecase

import com.drdisagree.xmorphclock.domain.editor.CustomFaces
import com.drdisagree.xmorphclock.domain.editor.FaceComposer
import com.drdisagree.xmorphclock.domain.model.ClockFace
import com.drdisagree.xmorphclock.domain.model.Composition
import com.drdisagree.xmorphclock.domain.model.CompositionDraft
import com.drdisagree.xmorphclock.domain.model.FaceKind
import com.drdisagree.xmorphclock.domain.repository.FaceRepository
import kotlinx.coroutines.flow.first

class SaveCompositionUseCase(
    private val faces: FaceRepository,
    private val apply: ApplyCompositionUseCase,
    private val delete: DeleteFaceUseCase
) {
    suspend operator fun invoke(draft: CompositionDraft, face: ClockFace) {
        val split = FaceComposer.decompose(face, draft.parts)
        if (split.composition.clockItem != null && split.clock != draft.parts.clock) save(draft.clockStyle, split.clock)
        val composition = saveWidgets(draft, split.composition, FaceComposer.itemWidgets(face, draft.parts))
        apply(clockStyle = draft.clockStyle, composition = composition)
        val kept = composition.widgetStyles
        draft.parts.composition.widgetStyles.filterNot { it in kept }.forEach { style ->
            val widget = draft.parts.widgets[style] ?: return@forEach
            if (widget.category == CustomFaces.ELEMENT_CATEGORY) delete(style, widget)
        }
    }

    private suspend fun saveWidgets(draft: CompositionDraft, composition: Composition, edited: Map<Int, ClockFace>): Composition {
        val owners = HashSet<Int>()
        val forked = HashSet<Int>()
        val items = composition.items.map { item ->
            if (item.clock) return@map item
            val original = draft.parts.widgets[item.style] ?: return@map item
            val widget = edited[item.id] ?: original
            val kind = FaceKind.of(item.style) ?: return@map item
            val library = !kind.isMine(item.style)
            if (!library && owners.add(item.style)) {
                if (widget != original) faces.saveFace(item.style, widget)
                return@map item
            }
            if (widget == original && !library) return@map item
            if (library) {
                val stock = faces.defaultFace(item.style)
                if (widget == stock) {
                    if (original != stock) forked += item.style
                    return@map item
                }
            }
            val category = if (CustomFaces.isPrivate(original)) original.category else CustomFaces.OWNED_CATEGORY
            val style = faces.createFace(kind, widget.copy(category = category))
            if (library) forked += item.style
            item.copy(style = style)
        }
        val updated = composition.copy(items = items)
        resetLibrary(forked)
        return updated
    }

    private suspend fun resetLibrary(styles: Set<Int>) {
        if (styles.isEmpty()) return
        val used = faces.faces(FaceKind.CLOCK).first()
            .filter { FaceKind.CLOCK.isMine(it.style) }
            .flatMapTo(HashSet()) { it.layout?.widgetStyles.orEmpty() }
        styles.filterNot { it in used }.forEach { faces.resetFace(it) }
    }

    private suspend fun save(style: Int, face: ClockFace) {
        if (face == faces.defaultFace(style)) faces.resetFace(style) else faces.saveFace(style, face)
    }
}
