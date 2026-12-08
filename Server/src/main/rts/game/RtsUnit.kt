package rts.game

import core.game.node.entity.Entity
import core.game.node.entity.combat.BattleState
import core.game.node.entity.combat.CombatStyle
import core.game.node.entity.combat.DeathTask
import core.game.node.entity.combat.ImpactHandler.HitsplatType
import core.game.node.entity.impl.Projectile
import core.game.node.entity.npc.NPC
import core.game.node.entity.npc.NPCBehavior
import core.game.node.entity.player.Player
import core.game.node.entity.skill.Skills
import core.game.system.config.NPCConfigParser
import core.game.world.map.Location
import core.game.world.map.path.Pathfinder
import core.game.world.update.flag.context.Animation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * A team-owned unit: a real cache NPC driven by the game instead of the stock NPC AI.
 *
 * The game calls [tick] once per game tick. Orders follow the usual RTS rules:
 * - [Order.Move] walks there and ignores enemies on the way.
 * - [Order.AttackMove] walks there but fights every enemy it meets.
 * - [Order.Attack] goes after one unit, player or building until it is dead or gone.
 * - [Order.Build] (workers) walks to a building site and builds it.
 * - [Order.Idle] guards the spot: it fights enemies that come within [UnitKind.sight] and walks back
 *   once they are dead or it has chased them more than [LEASH] tiles (a "defensive" stance).
 *
 * Combat is the game's own, not RuneScape's: every blow lands for [UnitKind.minHit]..[UnitKind.maxHit],
 * every [UnitKind.attackTicks] ticks, and there is no hit immunity, so focus fire works.
 */
class RtsUnit(val game: RtsGame, val team: Team, val kind: UnitKind, val npc: NPC) {
    sealed class Order {
        object Idle : Order()
        data class Move(val dest: Location) : Order()
        data class AttackMove(val dest: Location) : Order()
        data class Attack(val target: Target) : Order()
        data class Build(val building: Building) : Order()
        /** Workers: mend a finished, damaged building of their team (free, slower than building). */
        data class Repair(val building: Building) : Order()
    }

    /** Something a unit can attack. */
    sealed class Target {
        abstract val valid: Boolean

        data class OfEntity(val entity: Entity) : Target() {
            override val valid: Boolean get() = entity.isActive && !DeathTask.isDead(entity)
        }

        data class OfBuilding(val building: Building) : Target() {
            override val valid: Boolean get() = building.alive
        }
    }

    var order: Order = Order.Idle
        private set

    /** Where an idle unit stands guard. */
    var guard: Location = npc.location
        private set

    /** What the unit is fighting right now (from an order, or picked up on its own). */
    private var engaged: Target? = null
    private var nextAttackTick = 0
    private var pathDest: Location? = null
    private var nextPathTick = 0
    private var failedPaths = 0
    private var lastAttacker: Entity? = null
    private var lastAttackedTick = -100

    val alive: Boolean get() = npc.isActive && !DeathTask.isDead(npc)
    val location: Location get() = npc.location

    private val attackAnimation: Animation by lazy {
        val key = if (kind.range > 1) NPCConfigParser.RANGE_ANIMATION else NPCConfigParser.MELEE_ANIMATION
        val configured: Any? = npc.definition.getConfiguration<Any?>(key, null)
        val id = when (configured) {
            is Animation -> configured.id
            is Number -> configured.toInt()
            else -> 0
        }
        Animation(if (id > 0) id else if (kind.range > 1) 426 else 422)
    }

    fun order(newOrder: Order) {
        order = newOrder
        engaged = (newOrder as? Order.Attack)?.target
        pathDest = null
        nextPathTick = 0
        when (newOrder) {
            is Order.Move -> guard = newOrder.dest
            is Order.AttackMove -> guard = newOrder.dest
            Order.Idle -> guard = npc.location
            else -> {}
        }
        if (newOrder is Order.Move || newOrder is Order.Idle) npc.walkingQueue.reset()
    }

    /** Called when something hits this unit, so it can fight back. */
    fun attackedBy(attacker: Entity) {
        lastAttacker = attacker
        lastAttackedTick = game.tick
    }

    /** A free tile this unit is stepping onto to get off another unit's tile (see [RtsGame.spreadOut]). */
    private var sidestep: Location? = null

    /** Standing still (not walking anywhere), so it may be asked to step off a shared tile. */
    val settled: Boolean get() = sidestep == null && npc.walkingQueue.queue.isEmpty()

    /** Every tile under this unit (more than one for big units). */
    fun tiles(at: Location = location): List<Location> {
        val size = npc.size()
        if (size <= 1) return listOf(at)
        val out = ArrayList<Location>(size * size)
        for (x in 0 until size) for (y in 0 until size) out += at.transform(x, y, 0)
        return out
    }

    /** Whether standing at [spot] still lets this unit do what it is doing (fight its target, build its site, guard). */
    fun canStandAt(spot: Location): Boolean {
        val o = order
        if (kind.worker && o is Order.Build) return o.building.distanceTo(spot) <= 1
        if (kind.worker && o is Order.Repair) return o.building.distanceTo(spot) <= 1
        val target = engaged
        if (target != null && target.valid) {
            val d = when (target) {
                is Target.OfEntity -> edgeDistance(spot, npc.size(), target.entity.location, target.entity.size())
                is Target.OfBuilding -> target.building.distanceTo(spot)
            }
            return d in 1..kind.range
        }
        if (o == Order.Idle) return guard.withinMaxnormDistance(spot, LEASH)
        return true
    }

    /** Steps onto the free tile [spot]; an idle unit also guards from there, so it doesn't walk back. */
    fun sidestepTo(spot: Location) {
        val path = Pathfinder.find(npc, spot, true, Pathfinder.SMART)
        if (path.points.isEmpty()) return
        sidestep = spot
        if (order == Order.Idle) guard = spot
        path.walk(npc)
        npc.walkingQueue.isRunning = kind.runs
    }

    fun tick() {
        if (!alive) return
        sidestep?.let { if (it == location || npc.walkingQueue.queue.isEmpty()) sidestep = null }
        if (kind.worker) {
            tickWorker()
            return
        }
        when (val o = order) {
            is Order.Move -> {
                if (arrived(o.dest)) order(Order.Idle) else moveTowards(o.dest)
            }
            is Order.Attack -> {
                if (!o.target.valid) {
                    order(Order.Idle)
                } else {
                    engage(o.target)
                }
            }
            is Order.AttackMove -> {
                val target = currentOrNewTarget(location, kind.sight)
                if (target != null) {
                    engage(target)
                } else if (arrived(o.dest)) {
                    order(Order.Idle)
                } else {
                    moveTowards(o.dest)
                }
            }
            is Order.Build, is Order.Repair -> order(Order.Idle) // only workers build
            Order.Idle -> tickIdle()
        }
    }

    private fun tickIdle() {
        val chasing = engaged
        if (chasing != null && chasing.valid && guard.withinMaxnormDistance(location, LEASH)) {
            engage(chasing)
            return
        }
        engaged = null
        val target = newTarget(location, kind.sight)
        if (target != null) {
            engage(target)
            return
        }
        if (!guard.withinMaxnormDistance(location, 1)) moveTowards(guard)
    }

    private fun tickWorker() {
        val o = order
        when (o) {
            is Order.Build -> {
                val b = o.building
                if (!b.alive || b.complete) {
                    // Help with the next unfinished site nearby, if any.
                    val next = game.unfinishedNear(team, location, 12)
                    if (next != null) order(Order.Build(next)) else order(Order.Idle)
                    return
                }
                if (b.distanceTo(npc) <= 1) {
                    if (sidestep == null) npc.walkingQueue.reset()
                    npc.faceLocation(b.centre)
                    if (game.tick >= nextAttackTick) {
                        npc.animate(BUILD_ANIMATION)
                        nextAttackTick = game.tick + 4
                    }
                    b.build(1)
                } else {
                    val spot = b.perimeter(location).firstOrNull() ?: return
                    moveTowards(spot)
                }
            }
            is Order.Repair -> {
                val b = o.building
                if (!b.damaged) {
                    // Mend the next damaged building nearby, if any.
                    val next = game.damagedNear(team, location, 12)
                    if (next != null) order(Order.Repair(next)) else order(Order.Idle)
                    return
                }
                if (b.distanceTo(npc) <= 1) {
                    if (sidestep == null) npc.walkingQueue.reset()
                    npc.faceLocation(b.centre)
                    if (game.tick >= nextAttackTick) {
                        npc.animate(BUILD_ANIMATION)
                        nextAttackTick = game.tick + 4
                    }
                    b.repair(1)
                } else {
                    val spot = b.perimeter(location).firstOrNull() ?: return
                    moveTowards(spot)
                }
            }
            is Order.Move, is Order.AttackMove -> {
                val dest = if (o is Order.Move) o.dest else (o as Order.AttackMove).dest
                if (arrived(dest)) order(Order.Idle) else moveTowards(dest)
            }
            else -> {}
        }
    }

    /** The current target if still worth fighting, else a new one within [radius] of [from]. */
    private fun currentOrNewTarget(from: Location, radius: Int): Target? {
        val current = engaged
        if (current != null && current.valid && distanceTo(current) <= radius + 4) return current
        engaged = null
        return newTarget(from, radius)
    }

    /** Whoever hit us lately, else the nearest enemy unit or player, else the nearest enemy building. */
    private fun newTarget(from: Location, radius: Int): Target? {
        val attacker = lastAttacker
        if (attacker != null && game.tick - lastAttackedTick < 10 && attacker.isActive && !DeathTask.isDead(attacker) &&
            game.isEnemy(team, attacker) && attacker.location.withinMaxnormDistance(location, radius + 6)
        ) {
            return Target.OfEntity(attacker).also { engaged = it }
        }
        val enemy = game.nearestEnemy(team, from, radius)
        if (enemy != null) return Target.OfEntity(enemy).also { engaged = it }
        val building = game.nearestEnemyBuilding(team, from, max(radius - 1, 5))
        if (building != null) return Target.OfBuilding(building).also { engaged = it }
        return null
    }

    private fun distanceTo(target: Target): Int = when (target) {
        is Target.OfEntity -> edgeDistance(npc, target.entity)
        is Target.OfBuilding -> target.building.distanceTo(npc)
    }

    private fun engage(target: Target) {
        engaged = target
        val dist = distanceTo(target)
        if (dist <= kind.range && dist >= 1) {
            if (sidestep == null) npc.walkingQueue.reset()
            pathDest = null
            when (target) {
                is Target.OfEntity -> npc.face(target.entity)
                is Target.OfBuilding -> npc.faceLocation(target.building.centre)
            }
            if (game.tick >= nextAttackTick) {
                nextAttackTick = game.tick + kind.attackTicks
                strike(target, dist)
            }
            return
        }
        when (target) {
            is Target.OfEntity -> {
                // Close in: path to the target's tile again whenever it has moved.
                moveTowards(target.entity.location, repathEvery = 2)
            }
            is Target.OfBuilding -> {
                val spot = if (kind.range > 1) {
                    target.building.perimeter(location, ring = minOf(kind.range, 4)).firstOrNull()
                } else {
                    target.building.perimeter(location).firstOrNull()
                } ?: return
                moveTowards(spot)
            }
        }
    }

    private fun strike(target: Target, dist: Int) {
        npc.animate(attackAnimation)
        val damage = if (kind.maxHit <= 0) 0 else kind.minHit + game.random.nextInt(kind.maxHit - kind.minHit + 1)
        val delay = if (kind.range > 1) 1 + dist / 3 else 0
        when (target) {
            is Target.OfEntity -> {
                val victim = target.entity
                if (kind.projectile >= 0) Projectile.ranged(npc, victim, kind.projectile, 40, 36, 30, 15).send()
                game.unitOf(victim)?.attackedBy(npc)
                if (delay == 0) victim.impactHandler.manualHit(npc, damage, HitsplatType.NORMAL)
                else victim.impactHandler.manualHit(npc, damage, HitsplatType.NORMAL, delay)
            }
            is Target.OfBuilding -> {
                val b = target.building
                if (kind.projectile >= 0) {
                    Projectile.create(npc.location, b.centre, kind.projectile, 40, 0, 30, 46 + dist * 5, 15, 0).send()
                }
                game.scheduleBuildingDamage(b, kind.buildingDamage, npc, delay)
            }
        }
    }

    /** At [dest], or as close as it can get (no path closer after a few tries). */
    private fun arrived(dest: Location): Boolean = location.withinMaxnormDistance(dest, if (kind.runs) 1 else 0) ||
        (pathDest == dest && failedPaths >= 3)

    /**
     * Walks towards [dest]. The pathfinder only searches the 104x104 tiles around the unit, so far
     * destinations are approached in legs of at most [LEG] tiles.
     */
    private fun moveTowards(dest: Location, repathEvery: Int = 10) {
        if (sidestep != null) return
        val queueEmpty = npc.walkingQueue.queue.isEmpty()
        if (pathDest == dest && !queueEmpty && game.tick < nextPathTick) return
        if (pathDest != dest) failedPaths = 0
        pathDest = dest
        nextPathTick = game.tick + repathEvery
        val dx = dest.x - location.x
        val dy = dest.y - location.y
        val far = max(abs(dx), abs(dy)) > LEG
        val leg = if (far) {
            val scale = LEG.toDouble() / max(abs(dx), abs(dy))
            Location.create(location.x + (dx * scale).toInt(), location.y + (dy * scale).toInt(), location.z)
        } else dest
        var path = Pathfinder.find(npc, leg, true, Pathfinder.SMART)
        if (path.points.isEmpty() && far) {
            // The straight-line leg ended somewhere unreachable; try a shorter one.
            val half = Location.create(location.x + dx.sign * minOf(abs(dx), LEG / 2), location.y + dy.sign * minOf(abs(dy), LEG / 2), location.z)
            path = Pathfinder.find(npc, half, true, Pathfinder.SMART)
        }
        if (path.points.isEmpty()) failedPaths++ else failedPaths = 0
        path.walk(npc)
        npc.walkingQueue.isRunning = kind.runs
    }

    override fun toString(): String = "${team.name} ${kind.displayName.lowercase()} (${npc.index})"

    /** Hooks the stock NPC code calls: switches off its AI, stops friendly fire and reports deaths. */
    class Behavior(private val unit: () -> RtsUnit?) : NPCBehavior() {
        /** For the startup class scanner, which builds every behavior once; it registers for no NPC ids. */
        constructor() : this({ null })

        override fun tick(self: NPC): Boolean = false

        override fun canBeAttackedBy(self: NPC, attacker: Entity, style: CombatStyle, shouldSendMessage: Boolean): Boolean {
            val u = unit() ?: return true
            if (!u.game.isEnemy(u.team, attacker)) {
                if (shouldSendMessage && attacker is Player) attacker.sendMessage("That unit is on your side.")
                return false
            }
            return true
        }

        override fun afterDamageReceived(self: NPC, attacker: Entity, state: BattleState) {
            unit()?.attackedBy(attacker)
        }

        override fun onDeathFinished(self: NPC, killer: Entity) {
            unit()?.let { it.game.onUnitDied(it, killer) }
        }
    }

    companion object {
        /** How far an idle unit chases before it walks back to its post. */
        const val LEASH = 12
        const val LEG = 40
        val BUILD_ANIMATION = Animation(898)

        /** Distance between the nearest tiles of two entities (for NPCs bigger than one tile). */
        fun edgeDistance(a: Entity, b: Entity): Int = edgeDistance(a.location, a.size(), b.location, b.size())

        /** Tiles between the nearest edges of two square areas (0 when they overlap). */
        fun edgeDistance(a: Location, aSize: Int, b: Location, bSize: Int): Int {
            val ax2 = a.x + aSize - 1
            val ay2 = a.y + aSize - 1
            val bx2 = b.x + bSize - 1
            val by2 = b.y + bSize - 1
            val dx = max(0, max(b.x - ax2, a.x - bx2))
            val dy = max(0, max(b.y - ay2, a.y - by2))
            return max(dx, dy)
        }

        fun setupStats(npc: NPC, kind: UnitKind) {
            npc.skills.setStaticLevel(Skills.HITPOINTS, kind.health)
            npc.skills.setLifepoints(kind.health)
        }
    }
}
