@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp.map

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.carapp.CarModel
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The map behind a place list, which in the Car App Library is the host's to draw: OpenStreetMap's
 * shapes in a plain style, in the colours of the theme setting, with the places' markers and a pin
 * that follows the phone. As in Android Auto it is only to be looked at. The list covers part of
 * it ([coveredLeft] or [coveredBottom] pixels), so what matters is fitted into the rest.
 */
@SuppressLint("ViewConstructor")
class PlaceMapView(context: Context, private val coveredLeft: Int, private val coveredBottom: Int) : View(context) {

    /** A place of the list, with the picture its row has, for where its marker names none. */
    class Listed(val row: Int, val place: Place, val picture: CarIcon?, val number: Int?)

    private class Marker(val at: WorldPoint, val look: PlaceMarker?, val icon: CarIcon?) {
        var row = -1
        /** For a plain marker, see [numbers]. */
        var number: Int? = null
        var picture: Drawable? = null
        /** Reads the picture; kept, as a picture on its way is for one view only. */
        var reader: ImageView? = null
    }

    private class Colors(
        val land: Int, val builtUp: Int, val green: Int, val water: Int, val building: Int,
        val street: Int, val mainRoad: Int, val name: Int, val partName: Int, val halo: Int,
        val pinEdge: Int, val note: Int, val noteText: Int,
    )

    private val density = resources.displayMetrics.density
    /** The whole world's width in pixels at zoom 0. */
    private val world = 256.0 * maxOf(1f, density * 0.75f)

    /** All the list's places, and those of the rows on screen: only these show. */
    private var all: List<Marker> = emptyList()
    private var places: List<Marker> = emptyList()
    private var rows: Set<Int>? = null
    /** The list's anchor, unless that is where the phone is. */
    private var anchor: Marker? = null
    /** Where the pin that follows the phone is, if there is one. */
    private var here: WorldPoint? = null
    private var follows = false
    /** The shown places: with the pins, what the map has to show. */
    private var spots: List<WorldPoint> = emptyList()
    private var camera: MapCamera? = null
    private var motion: ValueAnimator? = null
    /** Where the pin is headed. */
    private var pinTarget: WorldPoint? = null
    private var stopWatching: (() -> Unit)? = null
    /** The tiles of the last drawing: those still waiting but not among them are dropped. */
    @Volatile private var visible: Set<OsmTiles.Tile> = emptySet()

    private val area = Paint()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val regular = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val path = Path()

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, CORNER * density)
        }
    }

    /**
     * Shows a list of places around [listAnchor], with [phone] being where the phone is, followed
     * if the list asks for it ([showPhone]) or names no anchor. False if nothing says where to
     * look: then the map stays as it was.
     */
    fun show(
        listAnchor: Place?, listed: List<Listed>, onScreen: Set<Int>?, phone: WorldPoint?, showPhone: Boolean,
    ): Boolean {
        val center = listAnchor?.let(::point)
        // An app's anchor is usually where the phone was when it asked: one pin, which moves.
        val atPhone = phone != null && center != null && samePlace(center, phone)
        follows = showPhone || center == null || atPhone
        val newHere = phone?.takeIf { follows }
        val before = all.associateBy { it.at to it.icon }
        val shown = listed.mapNotNull { entry ->
            val at = point(entry.place) ?: return@mapNotNull null
            val look = entry.place.marker
            val icon = look?.icon ?: entry.picture
            if (look == null && icon == null) null
            else (before[at to icon] ?: read(Marker(at, look, icon))).also { it.row = entry.row; it.number = entry.number }
        }
        val newAnchor = center?.takeUnless { atPhone }?.let { read(Marker(it, listAnchor.marker, listAnchor.marker?.icon)) }
        val nowhere = listed.count { point(it.place) == null }
        Log.d(TAG, "listed=${listed.size} shown=${shown.size} without position=$nowhere " +
            "anchor=${center != null} phone=${newHere != null}")
        if (shown.isEmpty() && newAnchor == null && newHere == null && lastSeen == null) return false
        all = shown
        anchor = newAnchor
        rows = onScreen
        pick()
        // Until a new list has told which rows are on screen, the view stays as it is.
        if (onScreen != null || shown.isEmpty() || camera == null) moveTo(newHere ?: here.takeIf { follows })
        else {
            pinTarget = newHere ?: pinTarget.takeIf { follows }
            here = if (follows) here ?: pinTarget else null
            invalidate()
        }
        return true
    }

    /** The list now shows the rows [onScreen]: their places are marked, and framed. */
    fun showRows(onScreen: Set<Int>) {
        if (onScreen == rows) return
        rows = onScreen
        val before = spots
        pick()
        if (spots != before) moveTo(pinTarget) else invalidate()
    }

    private fun pick() {
        places = all.filter { rows?.contains(it.row) == true }
        spots = places.map { it.at }
    }

    private fun read(marker: Marker): Marker {
        val icon = marker.icon ?: return marker
        marker.reader = ImageView(context).also { reader ->
            CarModel.icon(reader, icon, null) { picture ->
                // Its own copy: a glyph is tinted for the pin, and the list shows it too.
                marker.picture = picture?.mutate()
                invalidate()
            }
        }
        return marker
    }

    /** Where the camera belongs with the phone at [phone]. */
    private fun target(phone: WorldPoint?, shown: List<WorldPoint> = spots): MapCamera? {
        if (width == 0 || height == 0) return null
        val focus = (listOfNotNull(phone, anchor?.at) + shown).ifEmpty { listOfNotNull(lastSeen) }
        return MapCamera.fit(
            focus, width, height,
            left = coveredLeft + EDGE * density, top = EDGE_TOP * density,
            right = width - EDGE * density, bottom = height - coveredBottom - EDGE_BOTTOM * density,
            world = world,
        )
    }

    /** Glides the pin to [phone] and the camera along. */
    private fun moveTo(phone: WorldPoint?) {
        motion?.cancel()
        pinTarget = phone
        (phone ?: anchor?.at ?: spots.firstOrNull())?.let { lastSeen = it }
        val to = target(phone)
        val from = camera
        val pin = here ?: phone
        if (to == null || from == null || !isAttachedToWindow || (to == from && phone == pin)) {
            here = phone
            camera = to
            invalidate()
            return
        }
        // Where the way ends is read first. On the way only what is at hand is drawn, so that
        // nothing is fetched for views that merely pass by.
        requestTiles(to)
        motion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (abs(to.zoom - from.zoom) > 0.2) ZOOM_MS else MOVE_MS
            // Quick off the mark: while the list is scrolled one move follows another.
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val t = (it.animatedValue as Float).toDouble()
                camera = from.toward(to, t)
                here = if (phone == null || pin == null) phone else between(pin, phone, t)
                invalidate()
            }
            start()
        }
    }

    private fun between(a: WorldPoint, b: WorldPoint, t: Double) = WorldPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    // A map that opens on a list starts close to where one is: the rows are still to tell which
    // places they are, and the view then draws back to them.
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        motion?.cancel()
        here = pinTarget
        camera = target(here)
    }

    // ---------------------------------------------------------------- following the phone

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watch(windowVisibility == VISIBLE)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        watch(visibility == VISIBLE && isAttachedToWindow)
    }

    override fun onDetachedFromWindow() {
        watch(false)
        motion?.cancel()
        super.onDetachedFromWindow()
    }

    /** Only while the map can be seen. */
    private fun watch(on: Boolean) {
        if (!on) {
            stopWatching?.invoke()
            stopWatching = null
        } else if (stopWatching == null) {
            stopWatching = PhoneLocation.watch(context) { if (follows) moveTo(it) }
        }
    }

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        val night = CarRail.Settings.isNight(context)
        val colors = if (night) NIGHT else DAY
        canvas.drawColor(colors.land)
        val now = camera ?: return
        val size = world * 2.0.pow(now.zoom)
        fun screenX(x: Double) = (width / 2.0 + (x - now.center.x) * size).toFloat()
        fun screenY(y: Double) = (height / 2.0 + (y - now.center.y) * size).toFloat()
        drawTiles(canvas, now, colors)
        anchor?.let { drawMarker(canvas, it, screenX(it.at.x), screenY(it.at.y), colors, ANCHOR) }
        fun phonePin() {
            here?.let { drawPin(canvas, screenX(it.x), screenY(it.y), ANCHOR, colors.pinEdge, null, null) }
        }
        // Under numbered places, so that no number is hidden by the phone being next to it.
        val numbered = places.any { it.number != null }
        if (numbered) phonePin()
        // Lower ones over higher ones.
        for (marker in places.sortedBy { it.at.y }) {
            drawMarker(canvas, marker, screenX(marker.at.x), screenY(marker.at.y), colors, PIN)
        }
        if (!numbered) phonePin()
        drawAttribution(canvas, colors)
    }

    /** A tile as it lies on the screen: [clip] is its part of the view, drawn from [shapes]. */
    private class Piece(val clip: RectF, val shapes: MapTile, val left: Float, val top: Float, val size: Float)

    /** A tile the camera sees, with its place on the screen. */
    private class Spot(val id: OsmTiles.Tile, val left: Double, val top: Double, val size: Double)

    private fun seenBy(now: MapCamera): List<Spot> {
        val level = floor(now.zoom).toInt().coerceIn(0, OsmTiles.MAX_ZOOM)
        val count = 1 shl level
        val tile = world * 2.0.pow(now.zoom) / count
        val originX = now.center.x * count - width / 2.0 / tile
        val originY = now.center.y * count - height / 2.0 / tile
        val spots = ArrayList<Spot>()
        for (row in floor(originY).toInt()..floor(originY + height / tile).toInt()) {
            if (row !in 0 until count) continue
            for (column in floor(originX).toInt()..floor(originX + width / tile).toInt()) {
                spots += Spot(OsmTiles.Tile(level, Math.floorMod(column, count), row),
                    (column - originX) * tile, (row - originY) * tile, tile)
            }
        }
        return spots
    }

    private fun requestTiles(at: MapCamera) {
        val ids = seenBy(at).map { it.id }.toSet()
        visible = ids
        for (id in ids) {
            if (OsmTiles.cached(id) == null) OsmTiles.request(context, id, wanted = { id in visible }, arrived = ::invalidate)
        }
    }

    private fun drawTiles(canvas: Canvas, now: MapCamera, colors: Colors) {
        if (motion?.isRunning != true) requestTiles(now)
        val pieces = ArrayList<Piece>()
        for (spot in seenBy(now)) {
            val id = spot.id
            // By whole pixels, so that no seams show between tiles.
            val clip = RectF(spot.left.roundToInt().toFloat(), spot.top.roundToInt().toFloat(),
                (spot.left + spot.size).roundToInt().toFloat(), (spot.top + spot.size).roundToInt().toFloat())
            // Until a tile arrives, its part of a coarser one that is at hand stands in.
            var up = 0
            var shapes = OsmTiles.cached(id)
            while (shapes == null && up < minOf(4, id.zoom)) {
                up++
                shapes = OsmTiles.cached(OsmTiles.Tile(id.zoom - up, id.x shr up, id.y shr up))
            }
            if (shapes == null) {
                // Drawing back, the finer tiles that were just on screen stand in instead.
                finerThan(spot, pieces)
                continue
            }
            val within = (1 shl up) - 1
            pieces += Piece(clip, shapes, (spot.left - (id.x and within) * spot.size).toFloat(),
                (spot.top - (id.y and within) * spot.size).toFloat(), (spot.size * (1 shl up)).toFloat())
        }

        /** Draws in each tile's own coordinates; [draw] gets how many pixels one of those is. */
        fun each(draw: (MapTile, Float) -> Unit) {
            for (piece in pieces) {
                val scale = piece.size / MapTile.EXTENT
                canvas.save()
                canvas.clipRect(piece.clip)
                canvas.translate(piece.left, piece.top)
                canvas.scale(scale, scale)
                draw(piece.shapes, scale)
                canvas.restore()
            }
        }
        for (kind in MapTile.Area.entries) {
            area.color = when (kind) {
                MapTile.Area.BUILT_UP -> colors.builtUp
                MapTile.Area.GREEN -> colors.green
                MapTile.Area.WATER -> colors.water
            }
            each { shapes, _ -> canvas.drawPath(shapes.areas.getValue(kind), area) }
        }
        stroke.color = colors.water
        each { shapes, scale ->
            stroke.strokeWidth = 2 * density / scale
            canvas.drawPath(shapes.streams, stroke)
        }
        if (now.zoom >= BUILDINGS_FROM) {
            area.color = colors.building
            each { shapes, _ -> canvas.drawPath(shapes.buildings, area) }
        }
        // Wider the closer the view.
        val widening = 2.0.pow((now.zoom - 15) * 0.4).toFloat().coerceIn(0.5f, 2f)
        for (road in MapTile.Road.entries) {
            stroke.color = if (road <= MapTile.Road.STREET) colors.street else colors.mainRoad
            each { shapes, scale ->
                stroke.strokeWidth = road.widthDp * widening * density / scale
                canvas.drawPath(shapes.roads.getValue(road), stroke)
            }
        }
        drawNames(canvas, pieces, colors)
    }

    /** Adds what is at hand of the tiles up to three levels finer that make up [spot]. */
    private fun finerThan(spot: Spot, into: MutableList<Piece>) {
        for (down in 1..minOf(3, OsmTiles.MAX_ZOOM - spot.id.zoom)) {
            val side = 1 shl down
            val size = spot.size / side
            var found = false
            for (row in 0 until side) for (column in 0 until side) {
                val shapes = OsmTiles.cached(
                    OsmTiles.Tile(spot.id.zoom + down, spot.id.x * side + column, spot.id.y * side + row)) ?: continue
                val left = spot.left + column * size
                val top = spot.top + row * size
                into += Piece(RectF(left.roundToInt().toFloat(), top.roundToInt().toFloat(),
                    (left + size).roundToInt().toFloat(), (top + size).roundToInt().toFloat()),
                    shapes, left.toFloat(), top.toFloat(), size.toFloat())
                found = true
            }
            if (found) return
        }
    }

    /** The names of places, the important ones first; one that would cross another is left out. */
    private fun drawNames(canvas: Canvas, pieces: List<Piece>, colors: Colors) {
        val found = ArrayList<Triple<MapTile.Name, Float, Float>>()
        for (piece in pieces) {
            for (name in piece.shapes.names) {
                val x = piece.left + name.x * piece.size / MapTile.EXTENT
                val y = piece.top + name.y * piece.size / MapTile.EXTENT
                if (piece.clip.contains(x, y)) found += Triple(name, x, y)
            }
        }
        val taken = ArrayList<RectF>()
        for ((name, x, y) in found.sortedBy { it.first.rank }) {
            val text = if (name.town) name.text else name.text.uppercase()
            label.typeface = regular
            label.textSize = (if (name.town) 15 else 11) * density
            label.letterSpacing = if (name.town) 0f else 0.08f
            val half = label.measureText(text) / 2 + 4 * density
            val box = RectF(x - half, y - label.textSize, x + half, y + label.textSize / 2)
            if (taken.any { RectF.intersects(it, box) }) continue
            taken += box
            label.style = Paint.Style.STROKE
            label.strokeWidth = 3 * density
            label.color = colors.halo
            canvas.drawText(text, x, y, label)
            label.style = Paint.Style.FILL
            label.color = if (name.town) colors.name else colors.partName
            canvas.drawText(text, x, y, label)
        }
        label.letterSpacing = 0f
    }

    /** ([x], [y]) is the place itself, where the marker's tip is. */
    private fun drawMarker(canvas: Canvas, marker: Marker, x: Float, y: Float, colors: Colors, plain: Int) {
        val look = marker.look
        val picture = marker.picture
        // A picture of its own, or the row's where the marker has none, stands in a white tile.
        if (picture != null && (look?.iconType == PlaceMarker.TYPE_IMAGE || look?.icon == null)) {
            drawPictureMarker(canvas, picture, x, y)
            return
        }
        marker.number?.let {
            drawNumberMarker(canvas, it.toString(), x, y)
            return
        }
        val color = look?.color?.let { CarModel.color(it, plain) } ?: plain
        drawPin(canvas, x, y, color, if (plain == ANCHOR) colors.pinEdge else WHITE, look?.label?.toString(), picture)
    }

    /** A round head over its tip. */
    private fun drawPin(canvas: Canvas, x: Float, y: Float, color: Int, edge: Int, text: String?, picture: Drawable?) {
        val radius = PIN_RADIUS * density
        val head = y - PIN_HEIGHT * density + radius
        path.reset()
        path.moveTo(x, y)
        path.cubicTo(x - radius * 0.2f, y - radius * 0.7f, x - radius, head + radius * 0.8f, x - radius, head)
        path.arcTo(x - radius, head - radius, x + radius, head + radius, 180f, 180f, false)
        path.cubicTo(x + radius, head + radius * 0.8f, x + radius * 0.2f, y - radius * 0.7f, x, y)
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
        line.color = edge
        line.strokeWidth = 2.5f * density
        canvas.drawPath(path, line)
        when {
            picture != null -> {
                val half = (radius * 0.65f).toInt()
                picture.setBounds((x - half).toInt(), (head - half).toInt(), (x + half).toInt(), (head + half).toInt())
                picture.setTint(WHITE)
                picture.draw(canvas)
            }
            !text.isNullOrEmpty() -> {
                label.typeface = Typeface.DEFAULT_BOLD
                label.style = Paint.Style.FILL
                label.color = WHITE
                label.textSize = (if (text.length > 2) 10 else 13) * density
                canvas.drawText(text, x, head - (label.ascent() + label.descent()) / 2, label)
            }
            else -> {
                fill.color = if (color == ANCHOR) ANCHOR_DOT else WHITE
                canvas.drawCircle(x, head, radius * 0.38f, fill)
            }
        }
    }

    /** Android Auto's marker for a picture: a white tile with a point down to the place. */
    private fun drawPictureMarker(canvas: Canvas, picture: Drawable, x: Float, y: Float) {
        val bottom = drawBubble(canvas, x, y, BUBBLE_EDGE)
        val half = BUBBLE * density / 2
        val inset = 4 * density
        picture.setBounds((x - half + inset).toInt(), (bottom - 2 * half + inset).toInt(),
            (x + half - inset).toInt(), (bottom - inset).toInt())
        picture.draw(canvas)
    }

    /** Android Auto's marker for a plain place: the same tile with the place's number in the list. */
    private fun drawNumberMarker(canvas: Canvas, number: String, x: Float, y: Float) {
        val middle = drawBubble(canvas, x, y, BLACK) - BUBBLE * density / 2
        label.typeface = regular
        label.style = Paint.Style.FILL
        label.color = BLACK
        label.textSize = 20 * density
        canvas.drawText(number, x, middle - (label.ascent() + label.descent()) / 2, label)
    }

    /** A white tile with its point at ([x], [y]). Returns where the tile ends and the point begins. */
    private fun drawBubble(canvas: Canvas, x: Float, y: Float, edge: Int): Float {
        val half = BUBBLE * density / 2
        val bottom = y - POINT * density
        val corner = 6 * density
        path.reset()
        path.addRoundRect(x - half, bottom - 2 * half, x + half, bottom, corner, corner, Path.Direction.CW)
        val point = Path().apply {
            moveTo(x - POINT * density, bottom - density)
            lineTo(x, y)
            lineTo(x + POINT * density, bottom - density)
            close()
        }
        path.op(point, Path.Op.UNION)
        fill.color = WHITE
        canvas.drawPath(path, fill)
        line.color = edge
        line.strokeWidth = 2 * density
        canvas.drawPath(path, line)
        return bottom
    }

    private fun drawAttribution(canvas: Canvas, colors: Colors) {
        val text = OsmTiles.ATTRIBUTION
        label.typeface = regular
        label.style = Paint.Style.FILL
        label.textSize = 11 * density
        val w = label.measureText(text) + 12 * density
        val right = width - 16 * density
        // Held upright the list covers the bottom: the note then sits above it.
        val bottom = height - coveredBottom - 6 * density
        fill.color = colors.note
        canvas.drawRoundRect(right - w, bottom - 18 * density, right, bottom, 4 * density, 4 * density, fill)
        label.color = colors.noteText
        canvas.drawText(text, right - w / 2, bottom - 5 * density, label)
    }

    companion object {
        private const val TAG = "PlaceMap"
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val BLACK = 0xFF000000.toInt()
        private const val PIN = 0xFFD93025.toInt()
        private const val ANCHOR = 0xFF1967D2.toInt()
        private const val ANCHOR_DOT = 0xFF9DC1F5.toInt()
        private const val BUBBLE_EDGE = 0xFF5F6368.toInt()
        // Few and quiet colours, after Android Auto's map.
        private val DAY = Colors(
            land = 0xFFD3F1DF.toInt(), builtUp = 0xFFF3F5F6.toInt(), green = 0xFFC3EBD2.toInt(),
            water = 0xFF9FD4EE.toInt(), building = 0xFFE6E9EC.toInt(), street = 0xFFCBD3DD.toInt(),
            mainRoad = 0xFFAEBACA.toInt(), name = 0xFF202124.toInt(), partName = 0xFF5F6368.toInt(),
            halo = WHITE, pinEdge = WHITE, note = 0xCCFFFFFF.toInt(), noteText = 0xFF3C4043.toInt(),
        )
        private val NIGHT = Colors(
            land = 0xFF1D262C.toInt(), builtUp = 0xFF262E36.toInt(), green = 0xFF1B2D2C.toInt(),
            water = 0xFF10334A.toInt(), building = 0xFF2E3741.toInt(), street = 0xFF3C4753.toInt(),
            mainRoad = 0xFF55647A.toInt(), name = 0xFFE8EAED.toInt(), partName = 0xFF9AA0A6.toInt(),
            halo = 0xFF1D262C.toInt(), pinEdge = 0xFF0B3573.toInt(), note = 0xCC202124.toInt(),
            noteText = 0xFFBDC1C6.toInt(),
        )
        private const val BUILDINGS_FROM = 15.5
        private const val CORNER = 24
        private const val PIN_RADIUS = 16
        private const val PIN_HEIGHT = 46
        private const val BUBBLE = 38
        private const val POINT = 9
        /** Room kept around what has to be seen: for markers, the buttons above and the note below. */
        private const val EDGE = 48
        private const val EDGE_TOP = 104
        private const val EDGE_BOTTOM = 40
        private const val MOVE_MS = 600L
        private const val ZOOM_MS = 450L

        /** Where was looked last, for a list that says nothing of its own, such as a menu. */
        private var lastSeen: WorldPoint? = null
        /** Places this near each other (some 400 m) count as one. */
        private const val SAME_PLACE = 1.7e-5

        private fun samePlace(a: WorldPoint, b: WorldPoint) = abs(a.x - b.x) < SAME_PLACE && abs(a.y - b.y) < SAME_PLACE

        /**
         * The numbers of [rows] whose places have a plain marker, one with neither label nor
         * picture, by the row's index. Android Auto counts these and shows each as a white tile,
         * whatever color the app names; a marker the app styled itself has none.
         */
        fun numbers(rows: List<Row>): Map<Int, Int> = rows.indices.filter { i ->
            val marker = rows[i].metadata?.place?.marker
            marker != null && marker.icon == null && marker.label == null && rows[i].image == null
        }.withIndex().associate { (n, i) -> i to n + 1 }

        /** Null for no real place: apps that don't know one send latitude and longitude 0. */
        fun point(place: Place): WorldPoint? {
            val at = place.location
            if (abs(at.latitude) < 0.001 && abs(at.longitude) < 0.001) return null
            return WorldPoint.of(at.latitude, at.longitude)
        }
    }
}
