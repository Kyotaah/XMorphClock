package com.drdisagree.xmorphclock.domain.editor

import com.drdisagree.xmorphclock.domain.model.ClockFace
import com.drdisagree.xmorphclock.domain.model.ColumnNode
import com.drdisagree.xmorphclock.domain.model.ComposedFaces
import com.drdisagree.xmorphclock.domain.model.Composition
import com.drdisagree.xmorphclock.domain.model.CompositionItem
import com.drdisagree.xmorphclock.domain.model.FaceNode
import com.drdisagree.xmorphclock.domain.model.FacePlacement
import com.drdisagree.xmorphclock.domain.model.ItemState
import com.drdisagree.xmorphclock.domain.model.LayerNode
import com.drdisagree.xmorphclock.domain.model.RowNode
import com.drdisagree.xmorphclock.domain.model.StackNode

object FaceComposer {

    private val ITEM = Regex("^i(\\d+)\\.")

    fun prefix(id: Int): String = "i$id."

    fun itemOf(layerId: String): Int? = ITEM.find(layerId)?.groupValues?.get(1)?.toInt()

    fun isClockLayer(layerId: String): Boolean = itemOf(layerId) == null

    fun compose(parts: ComposedFaces): ClockFace {
        val clock = parts.clock
        val items = parts.composition.items
        val behind = parts.composition.behindDepth?.let { ids -> items.filter { it.id in ids }.mapTo(LinkedHashSet()) { ItemGroups.keyOfItem(it.id, it.clock) } }
        if (items.size == 1 && items[0].clock && items[0].isDefault) return if (clock.depthBehind == behind) clock else clock.copy(depthBehind = behind)
        val entries = items.mapNotNull { item ->
            val face = if (item.clock) clock else parts.widgets[item.style] ?: return@mapNotNull null
            item to face
        }
        fun rename(item: CompositionItem, node: FaceNode): FaceNode = if (item.clock) node else ids(node) { prefix(item.id) + it }
        fun tree(state: ItemState, pick: (CompositionItem, ClockFace) -> FaceNode, place: (CompositionItem, FaceNode) -> FacePlacement): FaceNode = StackNode(
            children = entries.map { (item, face) ->
                val node = FaceEditor.scaleNode(pick(item, face), item.scale(state))
                val placement = place(item, node)
                placed(rename(item, node), if (item.visible(state)) placement else placement.copy(hidden = true))
            }
        )
        val aod = items.any { it.hasAod } || entries.any { (_, face) -> face.aodLarge != null || face.aodSmall != null }
        return clock.copy(
            layers = entries.flatMap { (item, face) -> if (item.clock) face.layers else face.layers.map { it.copy(id = prefix(item.id) + it.id) } },
            large = tree(ItemState.LARGE, { _, face -> face.large }) { item, node -> item.large ?: node.placement },
            small = tree(ItemState.SMALL, { item, face -> if (item.followsLarge) face.large else face.small }) { item, node -> item.placement(ItemState.SMALL) ?: node.placement },
            aodLarge = if (aod) tree(ItemState.AOD_LARGE, { _, face -> face.aodLarge ?: face.large }) { item, node -> item.large ?: node.placement } else null,
            aodSmall = if (aod) tree(ItemState.AOD_SMALL, { item, face -> if (item.followsLarge) face.aodLarge ?: face.large else face.aodSmall ?: face.small }) { item, node -> item.placement(ItemState.SMALL) ?: node.placement } else null,
            depthBehind = behind
        )
    }

    fun decompose(face: ClockFace, parts: ComposedFaces): ComposedFaces {
        val items = parts.composition.items
        if (items.size == 1 && items[0].clock && items[0].isDefault) return parts.copy(clock = face.copy(depthBehind = null))
        val large = face.large as? StackNode ?: return parts
        val small = face.small as? StackNode ?: return parts
        val clockItem = items.firstOrNull { it.clock }
        val clock = clockItem?.let { item ->
            val largeChild = unscaled(child(large, item), item, ItemState.LARGE)
            val smallChild = unscaled(child(small, item), item, ItemState.SMALL)
            if (largeChild == null && smallChild == null) return@let null
            face.copy(
                depthBehind = null,
                layers = face.layers.filter { isClockLayer(it.id) },
                large = largeChild?.let { placed(it, parts.clock.large.placement) } ?: parts.clock.large,
                small = smallChild?.let { placed(it, parts.clock.small.placement) } ?: parts.clock.small,
                aodLarge = parts.clock.aodLarge?.let { own -> unscaled(child(face.aodLarge, item), item, ItemState.AOD_LARGE)?.let { placed(it, own.placement) } ?: own },
                aodSmall = parts.clock.aodSmall?.let { own -> unscaled(child(face.aodSmall, item), item, ItemState.AOD_SMALL)?.let { placed(it, own.placement) } ?: own }
            )
        } ?: parts.clock
        val linked = linkedItems(face, parts)
        val widgets = parts.widgets.toMutableMap()
        itemWidgets(face, parts, linked).entries.reversed().forEach { (id, widget) ->
            val style = items.first { it.id == id }.style
            widgets[style] = widget
        }
        val placed = items.map { item ->
            fun shown(root: FaceNode?): FacePlacement? = child(root, item)?.placement?.takeUnless { it.hidden }
            fun spot(root: FaceNode?): FacePlacement? = child(root, item)?.placement?.copy(hidden = false)
            val hidden = buildSet {
                if (shown(large) == null) add(ItemState.LARGE)
                if (shown(small) == null) add(ItemState.SMALL)
                if (face.aodLarge != null && shown(face.aodLarge) == null) add(ItemState.AOD_LARGE)
                if (face.aodSmall != null && shown(face.aodSmall) == null) add(ItemState.AOD_SMALL)
            }
            val keepsLink = item.id in linked
            item.copy(
                hidden = hidden,
                large = spot(large) ?: item.large,
                small = if (keepsLink) item.small else spot(small) ?: item.small,
                smallLinked = keepsLink,
                smallScale = if (item.followsLarge && !keepsLink) item.largeScale else item.smallScale,
                aodLarge = item.aodLarge,
                aodSmall = item.aodSmall
            )
        }
        return ComposedFaces(clock, widgets, parts.composition.copy(items = placed))
    }

    fun itemWidgets(face: ClockFace, parts: ComposedFaces): Map<Int, ClockFace> {
        val items = parts.composition.items
        if (items.size == 1 && items[0].clock && items[0].isDefault) return emptyMap()
        return itemWidgets(face, parts, linkedItems(face, parts))
    }

    private fun itemWidgets(face: ClockFace, parts: ComposedFaces, linked: Set<Int>): Map<Int, ClockFace> {
        val large = face.large as? StackNode ?: return emptyMap()
        val small = face.small as? StackNode ?: return emptyMap()
        val result = LinkedHashMap<Int, ClockFace>()
        parts.composition.items.filterNot { it.clock }.forEach { item ->
            val original = parts.widgets[item.style] ?: return@forEach
            val prefix = prefix(item.id)
            val largeChild = unscaled(child(large, item), item, ItemState.LARGE)
            val smallChild = if (item.id in linked) null else unscaled(child(small, item), item, ItemState.SMALL)
            if (largeChild == null && smallChild == null) return@forEach
            val rebuilt = original.copy(
                layers = face.layers.filter { it.id.startsWith(prefix) }.map { it.copy(id = it.id.removePrefix(prefix)) },
                large = largeChild?.let { placed(ids(it) { id -> id.removePrefix(prefix) }, original.large.placement) } ?: original.large,
                small = smallChild?.let { placed(ids(it) { id -> id.removePrefix(prefix) }, original.small.placement) } ?: original.small
            )
            result[item.id] = rebuilt.copy(
                aodLarge = ItemGrouping.syncAod(rebuilt.large, original.aodLarge),
                aodSmall = ItemGrouping.syncAod(rebuilt.small, original.aodSmall)
            )
        }
        return result
    }

    private fun linkedItems(face: ClockFace, parts: ComposedFaces): Set<Int> {
        val large = face.large as? StackNode ?: return emptySet()
        val small = face.small as? StackNode ?: return emptySet()
        fun linkedCopy(item: CompositionItem): FaceNode? {
            val widget = parts.widgets[item.style] ?: return null
            val node = FaceEditor.scaleNode(widget.large, item.largeScale)
            return placed(ids(node) { prefix(item.id) + it }, item.large ?: node.placement)
        }
        return parts.composition.items.filter { item ->
            if (!item.followsLarge) return@filter false
            val current = child(small, item)?.let(::visible) ?: return@filter false
            current == child(large, item)?.let(::visible) || current == linkedCopy(item)?.let(::visible)
        }.mapTo(HashSet()) { it.id }
    }

    private fun child(root: FaceNode?, item: CompositionItem): FaceNode? = (root as? StackNode)?.children?.firstOrNull { node ->
        val first = firstLayer(node) ?: return@firstOrNull false
        if (item.clock) isClockLayer(first) else itemOf(first) == item.id
    }

    private fun unscaled(node: FaceNode?, item: CompositionItem, state: ItemState): FaceNode? =
        node?.let { FaceEditor.scaleNode(it, 1f / item.scale(state)) }

    fun syncLinked(before: ClockFace, after: ClockFace, composition: Composition): ClockFace {
        val large = after.large as? StackNode ?: return after
        val small = after.small as? StackNode ?: return after
        val linked = composition.items.filter { item ->
            item.followsLarge && childOf(before.small, item.id)?.let(::visible) == childOf(before.large, item.id)?.let(::visible)
        }.map { it.id }.toSet()
        if (linked.isEmpty()) return after
        fun synced(target: StackNode, source: StackNode): StackNode = target.copy(
            children = target.children.map { node ->
                val id = firstLayer(node)?.let(::itemOf) ?: return@map node
                if (id !in linked) return@map node
                val copy = source.children.firstOrNull { firstLayer(it)?.let(::itemOf) == id } ?: return@map node
                placed(copy, copy.placement.copy(hidden = node.placement.hidden))
            }
        )
        val aodSource = after.aodLarge as? StackNode ?: large
        return after.copy(
            small = synced(small, large),
            aodSmall = (after.aodSmall as? StackNode)?.let { synced(it, aodSource) } ?: after.aodSmall
        )
    }

    private fun childOf(root: FaceNode?, id: Int): FaceNode? =
        (root as? StackNode)?.children?.firstOrNull { node -> firstLayer(node)?.let(::itemOf) == id }

    private fun visible(node: FaceNode): FaceNode = placed(node, node.placement.copy(hidden = false))

    private fun firstLayer(node: FaceNode): String? = when (node) {
        is LayerNode -> node.id
        is RowNode -> node.children.firstNotNullOfOrNull(::firstLayer)
        is ColumnNode -> node.children.firstNotNullOfOrNull(::firstLayer)
        is StackNode -> node.children.firstNotNullOfOrNull(::firstLayer)
    }

    private fun placed(node: FaceNode, placement: FacePlacement): FaceNode = when (node) {
        is LayerNode -> node.copy(placement = placement)
        is RowNode -> node.copy(placement = placement)
        is ColumnNode -> node.copy(placement = placement)
        is StackNode -> node.copy(placement = placement)
    }

    private fun ids(node: FaceNode, rename: (String) -> String): FaceNode = when (node) {
        is LayerNode -> node.copy(id = rename(node.id))
        is RowNode -> node.copy(children = node.children.map { ids(it, rename) })
        is ColumnNode -> node.copy(children = node.children.map { ids(it, rename) })
        is StackNode -> node.copy(children = node.children.map { ids(it, rename) })
    }
}
