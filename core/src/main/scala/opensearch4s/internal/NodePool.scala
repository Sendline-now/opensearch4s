package opensearch4s.internal

import java.net.URI
import java.util.concurrent.atomic.{AtomicInteger, AtomicLongArray}

import scala.concurrent.duration.FiniteDuration

private[opensearch4s] final class NodePool(val nodes: Vector[URI], rest: FiniteDuration, nanoTime: () => Long = () => System.nanoTime()):
  private val turn      = AtomicInteger(0)
  private val restUntil = AtomicLongArray(nodes.map(_ => nanoTime()).toArray)

  def next(): Int =
    val start = Math.floorMod(turn.getAndIncrement(), nodes.length)
    val now   = nanoTime()

    nodes.indices.iterator
      .map(offset => (start + offset) % nodes.length)
      .find(index => restUntil.get(index) - now <= 0)
      .getOrElse(start)
  end next

  def hasRested: Boolean =
    val now = nanoTime()
    nodes.indices.exists(index => restUntil.get(index) - now <= 0)

  def failed(index: Int): Unit = restUntil.set(index, nanoTime() + rest.toNanos)

  def answered(index: Int): Unit = restUntil.set(index, nanoTime())
