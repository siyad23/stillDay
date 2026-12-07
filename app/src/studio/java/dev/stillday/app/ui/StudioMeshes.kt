package dev.stillday.app.ui

import dev.stillday.domain.DayBlockKind
import kotlin.math.*

private data class Point(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Point) = Point(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Point) = Point(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Float) = Point(x * scale, y * scale, z * scale)
    fun unit(): Point = this * (1f / sqrt(x*x + y*y + z*z).coerceAtLeast(.00001f))
    fun cross(other: Point) = Point(y*other.z-z*other.y, z*other.x-x*other.z, x*other.y-y*other.x)
}

/** Interleaved position, normal and RGB for the lit, editable models. */
private class Model {
    private val values = ArrayList<Float>()
    fun vertices() = values.toFloatArray()

    private fun vertex(point: Point, normal: Point, color: Int) {
        values.add(point.x); values.add(point.y); values.add(point.z)
        values.add(normal.x); values.add(normal.y); values.add(normal.z)
        values.add((color shr 16 and 255)/255f); values.add((color shr 8 and 255)/255f); values.add((color and 255)/255f)
    }

    private fun grid(columns: Int, rows: Int, color: Int, sample: (Int, Int) -> Pair<Point, Point>) {
        val vertices = Array(rows + 1) { row -> Array(columns + 1) { col -> sample(col, row) } }
        for (row in 0 until rows) for (col in 0 until columns) {
            val a = vertices[row][col]
            val b = vertices[row][col + 1]
            val c = vertices[row + 1][col]
            val d = vertices[row + 1][col + 1]
            for ((point, normal) in arrayOf(a,b,c,b,d,c)) vertex(point, normal, color)
        }
    }

    fun block(x: Float, y: Float, z: Float, width: Float, height: Float, depth: Float,
        color: Int, radius: Float = .08f, turn: Float = 0f, tilt: Float = 0f) {
        val half = Point(width/2, height/2, depth/2)
        val r = radius.coerceAtMost(minOf(half.x, half.y, half.z) * .98f)
        val core = half - Point(r,r,r)
        val center = Point(x,y,z)
        fun steps(edge: Float) = floatArrayOf(-edge,-edge+.28f*r,-edge+r,edge-r,edge-.28f*r,edge)
        val xs = steps(half.x); val ys = steps(half.y); val zs = steps(half.z)
        val angle = Math.toRadians(turn.toDouble())
        val pitch = Math.toRadians(tilt.toDouble())
        val ca = cos(angle).toFloat(); val sa = sin(angle).toFloat()
        val ct = cos(pitch).toFloat(); val st = sin(pitch).toFloat()
        fun rotate(p: Point): Point {
            val vertical = p.y*ct-p.z*st
            val depth = p.y*st+p.z*ct
            return Point(p.x*ca+depth*sa, vertical, depth*ca-p.x*sa)
        }
        for (side in listOf(-1,1)) for (axis in 0..2) {
            grid(5,5,color) { u,v ->
                val box = when (axis) {
                    0 -> Point(half.x*side,ys[u],zs[v])
                    1 -> Point(xs[u],half.y*side,zs[v])
                    else -> Point(xs[u],ys[v],half.z*side)
                }
                val inset = Point(box.x.coerceIn(-core.x,core.x),
                    box.y.coerceIn(-core.y,core.y),box.z.coerceIn(-core.z,core.z))
                val normal = (box-inset).unit()
                center + rotate(inset + normal*r) to rotate(normal)
            }
        }
    }

    fun oval(x: Float, y: Float, z: Float, rx: Float, ry: Float, rz: Float, color: Int) {
        val center = Point(x,y,z)
        grid(24,12,color) { col,row ->
            val u = col*2.0*PI/24
            val v = row*PI/12
            val normal = Point((cos(u)*sin(v)).toFloat(),cos(v).toFloat(),(sin(u)*sin(v)).toFloat())
            center + Point(normal.x*rx,normal.y*ry,normal.z*rz) to Point(normal.x/rx,normal.y/ry,normal.z/rz).unit()
        }
    }

    fun wire(points: List<Triple<Float,Float,Float>>, radius: Float, color: Int) {
        val path = points.map { (x,y,z) -> Point(x,y,z) }
        grid(8,path.lastIndex,color) { col,row ->
            val direction = (path[(row+1).coerceAtMost(path.lastIndex)]-path[(row-1).coerceAtLeast(0)]).unit()
            val guide = if (abs(direction.y)<.95f) Point(0f,1f,0f) else Point(1f,0f,0f)
            val a = direction.cross(guide).unit()
            val b = direction.cross(a)
            val angle = col*PI/4
            val normal = a*cos(angle).toFloat()+b*sin(angle).toFloat()
            path[row]+normal*radius to normal
        }
    }

    fun ring(x: Float, y: Float, z: Float, radius: Float, tube: Float, color: Int, upright: Boolean = false) {
        wire((0..36).map { i ->
            val angle=i*PI/18
            val a=radius*cos(angle).toFloat()
            val b=radius*sin(angle).toFloat()
            if (upright) Triple(x+a,y+b,z) else Triple(x+a,y,z+b)
        },tube,color)
    }
}

private const val Paper = 0xECE4CE
private const val Graphite = 0x34383A
private const val Copper = 0xBF5537
private const val Sand = 0xB3865E
private const val Sage = 0x527D6B
private const val Ink = 0x203744
private const val Gold = 0xEDAF4D
private const val Steel = 0x929797

internal fun studioMesh(kind: DayBlockKind): FloatArray = Model().apply {
    when (kind) {
        DayBlockKind.LAB -> oscilloscope()
        DayBlockKind.CLASS -> lectureBoard()
        DayBlockKind.MEAL -> cafeteriaTray()
        DayBlockKind.STUDY -> notebook()
        DayBlockKind.PROJECT -> projectBench()
        DayBlockKind.PRAYER -> prayerMat()
        DayBlockKind.ASSESSMENT -> clipboard()
        DayBlockKind.TRAVEL -> travelCase()
        DayBlockKind.SLEEP -> bed()
        DayBlockKind.ROUTINE -> laundry()
        DayBlockKind.PREPARATION -> backpack()
        DayBlockKind.REST -> tea()
    }
}.vertices()

private fun Model.oscilloscope() {
    block(0f,.13f,-.12f,2.65f,.18f,1.52f,Sand,.09f)
    for (x in listOf(-.89f,.89f)) block(x,.29f,.14f,.29f,.16f,.6f,Graphite)
    block(0f,.94f,-.29f,2.34f,1.27f,1.03f,0x52657A,.18f)
    block(0f,.94f,.25f,2.19f,1.12f,.20f,Steel,.10f)
    block(-.32f,1.01f,.37f,1.44f,.88f,.13f,Graphite,.12f)
    block(-.32f,1.01f,.45f,1.29f,.73f,.08f,0x19382F,.1f)
    for (i in -3..3) block(-.32f+i*.16f,1.01f,.50f,.011f,.62f,.01f,0x3C6655)
    for (i in -2..2) block(-.32f,1.01f+i*.12f,.50f,1.15f,.011f,.01f,0x3C6655)
    wire((0..48).map { i -> Triple(-.88f+i*.023f,1.01f+.16f*sin(i*.248f),.532f) },.021f,0xB5E88B)
    oval(.72f,1.25f,.39f,.19f,.19f,.13f,Gold)
    block(.72f,1.31f,.518f,.025f,.105f,.023f,Graphite,tilt=8f)
    for (y in listOf(.7f,.93f)) oval(.72f,y,.39f,.103f,.103f,.079f,Ink)
    for (x in listOf(-.84f,-.59f,-.34f)) oval(x,.49f,.37f,.067f,.045f,.068f,Steel)
    for (i in 0..5) block(.40f+i*.091f,1.577f,-.34f,.036f,.018f,.59f,Ink)
    wire((0..48).map { i ->
        val t=i/48f; val angle=5.4f*t
        Triple(.32f+.60f*cos(angle),.258f+.08f*sin(PI.toFloat()*t),.75f+.28f*sin(angle))
    },.051f,Copper)
    block(.18f,.29f,.86f,.55f,.10f,.13f,Graphite,.05f,turn=-25f)
    block(-.12f,.29f,.73f,.26f,.035f,.036f,Steel,.014f,turn=-25f)
}

private fun Model.lectureBoard() {
    block(0f,.15f,0f,2.87f,.22f,1.19f,Sand)
    for (x in listOf(-1.05f,1.05f)) block(x,.70f,-.30f,.16f,1.2f,.15f,Graphite)
    block(0f,1.20f,-.33f,2.54f,1.43f,.23f,0xAA835B,.13f)
    block(0f,1.23f,-.19f,2.31f,1.19f,.10f,0x2D574C,.045f)
    block(.03f,.68f,-.06f,2.4f,.075f,.24f,Graphite)
    wire((0..30).map { Triple(-.97f+it*.038f,.83f+(.53f*cos(it*.11f)).absoluteValue,-.116f) },.013f,0xF2EDCD)
    wire(listOf(Triple(.36f,.91f,-.12f),Triple(.94f,.91f,-.12f),Triple(.79f,1.57f,-.12f),Triple(.36f,.91f,-.12f)),.013f,0xB0D7A6)
    block(.54f,.75f,.035f,.32f,.07f,.10f,Paper,.03f,turn=8f)
    block(-.21f,.32f,.33f,.72f,.14f,.37f,Copper,.045f,turn=18f)
    block(-.21f,.33f,.347f,.67f,.09f,.362f,Paper,.025f,turn=18f)
}

private fun Model.cafeteriaTray() {
    block(0f,.22f,0f,2.87f,.32f,1.76f,Copper,.17f)
    block(0f,.39f,0f,2.53f,.08f,1.40f,0xE19A71,.04f)
    oval(-.28f,.48f,.08f,.75f,.13f,.64f,Paper)
    ring(-.28f,.53f,.08f,.64f,.052f,Paper)
    oval(-.49f,.60f,.09f,.43f,.18f,.36f,0xF2DFB1)
    for (i in 0..11) {
        val angle=i*2.4f
        val distance=.094f*sqrt(i.toFloat())
        oval(-.49f+distance*cos(angle),.72f-.018f*i,.09f+distance*sin(angle),.076f,.047f,.045f,Paper)
    }
    for (i in 0..5) oval(.11f+.14f*cos(i.toFloat()),.59f,.15f+.23f*sin(i.toFloat()),.115f,.09f,.095f,
        if (i%2==0) Sage else Gold)
    block(.75f,.57f,.43f,.074f,.07f,.72f,Steel,.035f,turn=-13f)
    oval(.83f,.59f,.08f,.11f,.056f,.17f,Steel)
    oval(.88f,.63f,-.47f,.26f,.27f,.24f,0x508A89)
    oval(.88f,.85f,-.47f,.23f,.062f,.22f,0x284C4A)
    ring(.88f,.86f,-.47f,.23f,.035f,0x80AFA6)
}

private fun Model.notebook() {
    block(0f,.23f,0f,2.78f,.31f,1.77f,Sage,.12f,turn=-8f)
    for (x in listOf(-.68f,.68f)) {
        block(x,.40f,0f,1.30f,.19f,1.61f,Paper,.08f,turn=-8f)
        for (i in 0..8) block(x+.01f,.498f,-.59f+i*.142f,.96f,.009f,.013f,0xABAD9A)
    }
    for (i in 0..8) ring(0f,.48f,-.67f+i*.154f,.14f,.024f,Graphite,true)
    block(.55f,.57f,-.01f,.115f,.095f,1.15f,Gold,.044f,turn=-34f)
    oval(.86f,.57f,-.49f,.053f,.05f,.068f,Copper)
    block(-.92f,.51f,-.51f,.36f,.015f,.35f,0xC8D2A7,.03f)
}

private fun Model.projectBench() {
    for (x in listOf(-.99f,.99f)) for (z in listOf(-.54f,.54f)) block(x,.29f,z,.18f,.58f,.18f,Sand)
    block(0f,.65f,0f,2.83f,.23f,1.67f,Sand,.1f)
    block(-.17f,.81f,-.09f,1.89f,.11f,1.33f,Sage,.06f)
    block(-.23f,1.10f,-.16f,1.12f,.61f,.81f,Paper,.09f)
    // Offset roof panels and deeply inset window give the scale model depth.
    block(-.23f,1.43f,-.43f,1.33f,.13f,.61f,Copper,.045f,tilt=-22f)
    block(-.23f,1.43f,.11f,1.33f,.13f,.61f,Copper,.045f,tilt=22f)
    block(-.46f,1.12f,.248f,.32f,.27f,.041f,Ink,.028f)
    block(.10f,.995f,.25f,.23f,.39f,.045f,Sand,.037f)
    block(1.04f,.82f,.11f,.34f,.065f,1.25f,Gold,.04f,turn=8f)
    for(i in 0..8) block(1.02f,.86f,-.41f+i*.112f,.11f,.008f,.018f,Graphite,.006f)
}

private fun Model.prayerMat() {
    block(0f,.15f,.08f,2.29f,.23f,1.70f,0x745976,.11f)
    block(0f,.28f,.08f,2.06f,.055f,1.45f,0xA88391,.028f)
    for (i in -10..10) block(i*.10f,.18f,.94f,.047f,.072f,.17f,Paper,.023f)
    wire(listOf(Triple(-.67f,.32f,.64f),Triple(-.67f,.32f,-.31f),
        Triple(0f,.32f,-.57f),Triple(.67f,.32f,-.31f),Triple(.67f,.32f,.64f)),.025f,Paper)
    block(0f,.43f,-.53f,2.16f,.29f,.48f,0x88667B,.145f)
    oval(-1.12f,.44f,-.53f,.08f,.145f,.22f,Paper)
}

private fun Model.clipboard() {
    block(-.20f,.34f,0f,2.01f,.25f,1.79f,Sand,.11f,turn=-12f,tilt=8f)
    block(-.22f,.50f,.025f,1.72f,.08f,1.56f,Paper,.04f,turn=-12f,tilt=8f)
    block(-.31f,.62f,-.51f,.71f,.14f,.28f,Steel,.06f,turn=-12f)
    for (i in 0..4) {
        block(-.72f,.56f,-.30f+i*.18f,.13f,.02f,.11f,Sage,.015f)
        block(-.16f,.56f,-.30f+i*.18f,.64f,.02f,.024f,Steel,.009f)
    }
    oval(.93f,.73f,-.21f,.46f,.46f,.20f,Copper)
    oval(.93f,.73f,-.01f,.37f,.37f,.048f,Paper)
    block(.93f,.87f,.06f,.04f,.28f,.026f,Ink)
    block(1.01f,.73f,.061f,.20f,.036f,.027f,Ink)
}

private fun Model.travelCase() {
    block(0f,.91f,0f,2.23f,1.49f,.92f,0x687A58,.23f)
    for (i in -3..3) block(i*.27f,.92f,.463f,.083f,1.12f,.07f,0x879877,.035f)
    for (x in listOf(-.85f,.85f)) oval(x,.22f,.20f,.16f,.16f,.15f,Graphite)
    for (x in listOf(-.38f,.38f)) block(x,1.73f,-.08f,.11f,.36f,.12f,Steel)
    block(0f,1.92f,-.08f,.91f,.16f,.18f,Graphite)
    block(.81f,1.24f,.51f,.29f,.44f,.06f,Gold,.045f,turn=-15f)
}

private fun Model.bed() {
    block(0f,.29f,0f,2.42f,.30f,1.89f,Sand,.10f)
    block(-1.1f,.7f,0f,.21f,1.08f,1.9f,Ink,.10f)
    block(0f,.52f,0f,2.17f,.26f,1.64f,Paper,.13f)
    block(.35f,.69f,0f,1.49f,.25f,1.66f,0x455F80,.12f)
    block(-.66f,.79f,0f,.52f,.27f,1.29f,Paper,.13f)
    for (z in listOf(-.54f,-.29f,-.04f,.21f,.46f)) block(.34f,.822f,z,1.20f,.014f,.024f,0x687D96)
}

private fun Model.laundry() {
    block(0f,.56f,0f,2.18f,.96f,1.35f,Sand,.17f)
    block(0f,1.03f,0f,2.29f,.18f,1.46f,0xD7BD91,.09f)
    for(i in -6..6) block(i*.15f,.55f,.68f,.06f,.75f,.03f,0xCEAE81,.015f)
    for(i in 0..2) block(-.17f,1.10f+i*.17f,.03f,1.48f-i*.15f,.23f,1f,
        listOf(0x526F85,0x789288,Paper)[i],.11f,turn=i*8f-9f)
}

private fun Model.backpack() {
    block(0f,.88f,0f,1.88f,1.63f,1.03f,0xBD823D,.30f)
    block(0f,.63f,.51f,1.53f,.74f,.31f,0xD19B57,.16f)
    block(0f,1.27f,.50f,1.70f,.33f,.26f,Sand,.13f)
    for(x in listOf(-.53f,.53f)) {
        block(x,1.03f,.70f,.16f,.71f,.07f,Graphite,.033f)
        block(x,.90f,.75f,.225f,.17f,.06f,Steel,.034f)
    }
    ring(0f,1.66f,-.22f,.26f,.057f,Graphite,true)
}

private fun Model.tea() {
    oval(0f,.19f,0f,1.22f,.16f,1.04f,Paper)
    oval(-.22f,.50f,0f,.65f,.37f,.60f,Sage)
    oval(-.22f,.78f,0f,.59f,.075f,.56f,0x4C2D20)
    ring(-.22f,.79f,0f,.59f,.064f,0x88A18B)
    ring(.43f,.55f,.04f,.28f,.085f,Sage,true)
    block(.69f,.34f,.29f,.85f,.064f,.078f,Steel,.03f,turn=25f)
}
