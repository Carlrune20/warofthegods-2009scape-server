package rts.game

import core.api.sendGraphics
import core.game.node.entity.Entity
import core.game.node.entity.combat.ImpactHandler.HitsplatType
import core.game.node.entity.impl.Projectile
import core.game.node.scenery.Scenery
import core.game.node.scenery.SceneryBuilder
import core.game.world.map.Location
import core.game.world.map.RegionManager
import core.game.world.update.flag.context.Graphics
import kotlin.math.abs
import kotlin.math.max

/**
 * A team's building: a group of scenery objects (its look, see [BuildingLooks]) with health, construction
 * progress and a training queue.
 *
 * Its footprint ([width] x [height] tiles from [origin], the south-west corner, turned [rotation] quarters
 * clockwise) is blocked for walking from the moment it is placed, so units never get walled in. The objects
 * shown follow its state: build stages while it goes up, the team's age when finished, damage stages as it
 * loses health (more worn and burning the lower it gets), and a ruin for a while after it falls. Only the
 * objects that differ between two looks are swapped.
 */
class Building(
    val game: RtsGame,
    val team: Team,
    val kind: BuildingKind,
    val origin: Location,
    val rotation: Int = 0,
) {
    val id = nextId++
    val width: Int = BuildingLooks.size(kind, rotation).first
    val height: Int = BuildingLooks.size(kind, rotation).second

    var health: Int = max(1, kind.health / 10)
        private set
    val maxHealth: Int get() = kind.health

    /** Work done, in worker-ticks, up to [BuildingKind.buildTicks]. */
    var progress = 0
        private set
    val complete: Boolean get() = progress >= kind.buildTicks
    var alive = true
        private set

    val queue = ArrayDeque<UnitKind>()
    var training: UnitKind? = null
        private set
    var trainTicksLeft = 0
        private set

    /** Research under way here (it takes the place of training), or null. */
    var research: Research? = null
        private set
    var researchTicksLeft = 0
        private set

    /** Where trained units walk to, or null to stay by the building. */
    var rally: Location? = null

    /** The sell chest of a finished drop-off building (town center, storehouse). */
    var chest: Scenery? = null
        private set

    /** The one worker working this farm. */
    var farmer: RtsUnit? = null

    /** Ticks left advancing to [ageUp]'s age, while this town center is doing that. */
    var ageUp: AgeStep? = null
        private set
    var ageUpTicksLeft = 0
        private set

    /** The look on show, as a map from part to the scenery object placed for it. */
    private val shown = LinkedHashMap<BuildingLooks.LookPart, UpperLocs.Placed>()
    var lookState = BuildingLooks.State(1, 0)
        private set
    private var shownAge = 0
    private var nextArrowTick = 0
    private var waitingForHousing = false

    /** Repair work not yet worth a whole hit point. */
    private var repairCarry = 0.0

    /** Game tick at which a ruin is cleared away, or -1. */
    var ruinUntil = -1
        private set

    val damaged: Boolean get() = alive && complete && health < maxHealth

    val centre: Location get() = origin.transform(width / 2, height / 2, 0)

    fun contains(x: Int, y: Int): Boolean = x >= origin.x && y >= origin.y && x < origin.x + width && y < origin.y + height

    /** Chebyshev distance from [loc] to the nearest footprint tile (0 inside). */
    fun distanceTo(loc: Location): Int {
        val dx = max(0, max(origin.x - loc.x, loc.x - (origin.x + width - 1)))
        val dy = max(0, max(origin.y - loc.y, loc.y - (origin.y + height - 1)))
        return max(dx, dy)
    }

    /** Distance to the nearest point of [entity]'s area (entities larger than one tile included). */
    fun distanceTo(entity: Entity): Int {
        val size = entity.size()
        var best = Int.MAX_VALUE
        for (x in 0 until size) for (y in 0 until size) best = minOf(best, distanceTo(entity.location.transform(x, y, 0)))
        return best
    }

    /** Walkable tiles in the ring just outside the footprint, nearest to [towards] first. */
    fun perimeter(towards: Location? = null, ring: Int = 1): List<Location> {
        val out = ArrayList<Location>()
        val minX = origin.x - ring
        val minY = origin.y - ring
        val maxX = origin.x + width - 1 + ring
        val maxY = origin.y + height - 1 + ring
        for (x in minX..maxX) for (y in minY..maxY) {
            if (x != minX && x != maxX && y != minY && y != maxY) continue
            if (RtsGame.walkable(x, y, origin.z)) out += Location.create(x, y, origin.z)
        }
        if (towards != null) out.sortBy { abs(it.x - towards.x) + abs(it.y - towards.y) }
        return out
    }

    fun place() {
        flagFootprint()
        refreshParts()
    }

    private fun flagFootprint() {
        for (x in 0 until width) for (y in 0 until height) {
            RegionManager.addClippingFlag(origin.z, origin.x + x, origin.y + y, false, FOOTPRINT_FLAG)
        }
    }

    /** Finished at once (starting town centers). */
    fun completeNow() {
        progress = kind.buildTicks
        health = maxHealth
        refreshParts()
        onComplete()
    }

    private fun onComplete() {
        if (kind.dropOff && chest == null) {
            // On the south side, as near the middle as the ground allows.
            val spot = perimeter(origin.transform(width / 2, -1, 0)).firstOrNull() ?: return
            chest = SceneryBuilder.add(Scenery(Economy.CHEST_ID, spot, 10, 0))
        }
    }

    /** One worker-tick of work. Returns true when this finished the building. */
    fun build(work: Int): Boolean {
        if (!alive || complete) return false
        val before = siteHealth(progress)
        progress = minOf(kind.buildTicks, progress + work)
        health = minOf(maxHealth, health + siteHealth(progress) - before)
        refreshParts()
        if (complete) {
            onComplete()
            game.onBuildingComplete(this)
            return true
        }
        return false
    }

    /** A site starts at a tenth of its health and gains the rest as it goes up. */
    private fun siteHealth(progress: Int): Int = maxHealth / 10 + (maxHealth - maxHealth / 10) * progress / kind.buildTicks

    fun damage(amount: Int, attacker: Entity?) {
        if (!alive || amount <= 0) return
        health -= amount
        game.onBuildingAttacked(this, attacker)
        if (health <= 0) {
            health = 0
            destroy(leaveRuin = true)
            game.onBuildingDestroyed(this, attacker)
        } else {
            refreshParts()
        }
    }

    /** Shows the look that matches construction progress, health and the team's age. */
    fun refreshParts() {
        if (!alive) return
        val state = BuildingLooks.State.of(complete, progress.toDouble() / kind.buildTicks, health.toDouble() / maxHealth)
        if (state == lookState && shownAge == team.age && shown.isNotEmpty()) return
        lookState = state
        shownAge = team.age
        show(BuildingLooks.parts(kind, team.god, team.age, rotation, state, id))
    }

    /** Swaps the objects on show for [parts], touching only those that differ. */
    private fun show(parts: List<BuildingLooks.LookPart>) {
        val wanted = parts.toHashSet()
        val gone = shown.keys.filter { it !in wanted }
        for (p in gone) UpperLocs.remove(shown.remove(p)!!)
        // Taking a solid object away clears its tile's 0x100 flag, which is also our footprint flag: put it back.
        if (gone.isNotEmpty() && alive) flagFootprint()
        for (p in parts) {
            if (p in shown) continue
            val loc = Location.create(origin.x + p.dx, origin.y + p.dy, origin.z + p.z)
            shown[p] = UpperLocs.add(p.id, loc, p.type, p.rotation)
        }
    }

    /** Takes a ruin's last objects away. */
    fun clearRuin() {
        for (o in shown.values) UpperLocs.remove(o)
        shown.clear()
        ruinUntil = -1
    }

    /** Dust and flames burst out where it fell (for show; nobody is hurt). */
    private fun collapse() {
        for (i in 0 until 4) {
            val at = origin.transform(game.random.nextInt(width), game.random.nextInt(height), 0)
            sendGraphics(Graphics(EXPLOSION_GFX), at)
        }
    }

    /** Smoke over a building below half health, flames and more smoke below a quarter (for show). */
    private fun smoulder() {
        if (lookState.damage < 2 || game.tick % 4 != id % 4) return
        val puffs = if (lookState.damage >= 3) 3 else 1
        repeat(puffs) {
            val at = origin.transform(game.random.nextInt(width), game.random.nextInt(height), 0)
            sendGraphics(Graphics(if (lookState.damage >= 3 && it == 0) FLAME_GFX else SMOKE_GFX, 100), at)
        }
    }

    /**
     * One worker-tick of repair on a finished, damaged building: free, and three times as slow as building it.
     * Returns true when it is back to full health.
     */
    fun repair(work: Int): Boolean {
        if (!alive || !complete || health >= maxHealth) return true
        repairCarry += maxHealth.toDouble() * work / (kind.buildTicks * REPAIR_SLOWER)
        val whole = repairCarry.toInt()
        if (whole > 0) {
            repairCarry -= whole
            health = minOf(maxHealth, health + whole)
            refreshParts()
        }
        return health >= maxHealth
    }

    /** Takes the building off the map. With [leaveRuin], a ruin stands for [RUIN_TICKS] before it is cleared. */
    fun destroy(leaveRuin: Boolean = false) {
        if (!alive) {
            if (!leaveRuin) clearRuin()
            return
        }
        alive = false
        if (leaveRuin) {
            show(BuildingLooks.parts(kind, team.god, team.age, rotation, BuildingLooks.State(0, 0, ruin = true), id))
            ruinUntil = game.tick + RUIN_TICKS
            collapse()
        } else {
            clearRuin()
        }
        chest?.let { SceneryBuilder.remove(it) }
        chest = null
        farmer = null
        // An unfinished age advance is refunded (the team may advance again at another town center).
        ageUp?.let { team.refund(it.cost, game.settings.deathmatch) }
        ageUp = null
        for (x in 0 until width) for (y in 0 until height) {
            RegionManager.removeClippingFlag(origin.z, origin.x + x, origin.y + y, false, FOOTPRINT_FLAG)
        }
        // Units in training or queued here are lost with the building, and so is research under way.
        training = null
        queue.clear()
        research = null
    }

    // ---- training ----

    /** Queues [kind]; the cost is paid now. Returns null when queued, or the reason it can't be. */
    fun enqueue(kind: UnitKind): String? {
        if (!alive) return "That building is gone."
        if (!complete) return "${this.kind.displayName} isn't finished yet."
        if (kind !in this.kind.trains) return "${this.kind.displayName} can't train ${kind.displayName.lowercase()}s."
        if (queue.size + (if (training != null) 1 else 0) >= MAX_QUEUE) return "The queue is full ($MAX_QUEUE)."
        if (!team.pay(kind.cost, game.settings.deathmatch)) return "Not enough resources: ${kind.displayName.lowercase()} costs ${kind.cost}."
        queue.addLast(kind)
        return null
    }

    /** Cancels the last queued unit, with a full refund. */
    fun cancelLast(): Boolean {
        val kind = queue.removeLastOrNull() ?: return false
        team.refund(kind.cost, game.settings.deathmatch)
        return true
    }

    // ---- research ----

    /** Starts [research] here; the cost is paid now. Returns null when started, or the reason it can't be. */
    fun startResearch(research: Research): String? {
        if (!alive) return "That building is gone."
        if (research.at != kind) return "${research.displayName} is researched at a ${research.at.displayName.lowercase()}."
        if (!complete) return "${kind.displayName} isn't finished yet."
        if (research in team.researched) return "${research.displayName} is already researched."
        if (team.researching(research) != null) return "${research.displayName} is already being researched."
        if (this.research != null || training != null) return "This ${kind.displayName.lowercase()} is busy."
        if (!team.pay(research.cost, game.settings.deathmatch)) return "Not enough resources: ${research.displayName} costs ${research.cost}."
        this.research = research
        researchTicksLeft = research.ticks
        return null
    }

    /** Stops the research under way here, with a full refund. */
    fun cancelResearch(): Boolean {
        val r = research ?: return false
        research = null
        team.refund(r.cost, game.settings.deathmatch)
        return true
    }

    private fun tickResearch() {
        val r = research ?: return
        if (--researchTicksLeft > 0) return
        research = null
        team.researched += r
        game.messageTeam(team, "${r.displayName} researched.")
    }

    /** Shoots now: it has a bow, and the research it needs, if any, is done. */
    val shoots: Boolean get() = kind.arrowRange > 0 && (kind.arrowsNeed == null || kind.arrowsNeed in team.researched)

    fun tick() {
        if (!alive) {
            if (ruinUntil in 0..game.tick) clearRuin()
            return
        }
        if (shownAge != team.age) refreshParts()
        if (!complete) return
        smoulder()
        when {
            ageUp != null -> tickAgeUp()
            research != null -> tickResearch()
            else -> tickTraining()
        }
        if (shoots) tickArrows()
    }

    // ---- ages ----

    /** Starts advancing the team to its next age; training waits meanwhile. Returns null, or why it can't. */
    fun startAgeUp(): String? {
        if (!alive) return "That building is gone."
        if (kind != BuildingKind.TOWN_CENTER) return "Only a town center can advance your age."
        if (!complete) return "The town center isn't finished yet."
        val step = AgeStep.after(team.age) ?: return "Your team is already in the last age."
        if (team.buildings.any { it.alive && it.ageUp != null }) return "Your team is already advancing to ${AgeStep.name(step.age)}."
        if (!team.pay(step.cost, game.settings.deathmatch)) return "Not enough resources: ${AgeStep.name(step.age)} costs ${step.cost}."
        ageUp = step
        ageUpTicksLeft = step.ticks
        game.messageTeam(team, "Your town center starts advancing to ${AgeStep.name(step.age)}.")
        return null
    }

    /** Stops advancing, with a full refund. */
    fun cancelAgeUp(): Boolean {
        val step = ageUp ?: return false
        ageUp = null
        team.refund(step.cost, game.settings.deathmatch)
        return true
    }

    private fun tickAgeUp() {
        val step = ageUp ?: return
        if (--ageUpTicksLeft > 0) return
        ageUp = null
        team.age = step.age
        game.broadcast("${team.coloured} has advanced to ${AgeStep.name(step.age)}.")
    }

    private fun tickTraining() {
        if (training == null) {
            val next = queue.firstOrNull() ?: return
            if (team.population() >= team.populationCap(game.settings.unitCap)) {
                if (!waitingForHousing) {
                    waitingForHousing = true
                    game.messageTeam(team, "Not enough housing to train a ${next.displayName.lowercase()}: build a house.")
                }
                return
            }
            waitingForHousing = false
            queue.removeFirst()
            training = next
            trainTicksLeft = next.trainTicks
        }
        if (--trainTicksLeft > 0) return
        val kind = training!!
        training = null
        val spot = perimeter(rally ?: game.enemyDirection(team, centre)).firstOrNull() ?: perimeter(ring = 2).firstOrNull() ?: return
        val unit = game.spawnUnit(team, kind, spot)
        unit.from = id
        rally?.let { unit.order(RtsUnit.Order.Move(it)) }
    }

    /** A volley of up to [BuildingKind.arrowVolley] arrows, each at a different enemy, the nearest first. */
    private fun tickArrows() {
        if (game.tick < nextArrowTick) return
        val range = kind.arrowRange
        val targets = game.nearestEnemies(team, centre, range + width / 2, kind.arrowVolley) { distanceTo(it) <= range }
        if (targets.isEmpty()) return
        nextArrowTick = game.tick + kind.arrowTicks
        val start = centre
        for (target in targets) {
            val dist = max(abs(start.x - target.location.x), abs(start.y - target.location.y))
            Projectile.create(start, target.location, ARROW_GFX, 80, 36, 0, 46 + dist * 5, 15, 0).send()
            val delay = 1 + dist / 4
            val damage = ARROW_MIN + game.random.nextInt(ARROW_MAX - ARROW_MIN + 1)
            target.impactHandler.manualHit(game.arrowSource(team), Style.RANGED.damageAgainst(game.styleOf(target), damage), HitsplatType.NORMAL, delay)
        }
    }

    override fun toString(): String = "${team.name} ${kind.displayName.lowercase()} #$id"

    companion object {
        private var nextId = 1

        /** Solid object flag, laid over the whole footprint. */
        const val FOOTPRINT_FLAG = 0x100
        const val REPAIR_SLOWER = 3
        /** About a minute. */
        const val RUIN_TICKS = 100
        const val SMOKE_GFX = 86
        const val FLAME_GFX = 453
        const val EXPLOSION_GFX = 157
        const val MAX_QUEUE = 10
        const val ARROW_GFX = 11
        const val ARROW_MIN = 4
        const val ARROW_MAX = 7
    }
}
