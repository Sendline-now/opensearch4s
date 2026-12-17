package opensearch4s.fields

final case class Bounds[+V](gt: Option[V] = None, gte: Option[V] = None, lt: Option[V] = None, lte: Option[V] = None):
  def map[W](f: V => W): Bounds[W] = Bounds(gt.map(f), gte.map(f), lt.map(f), lte.map(f))

object Bounds:
  def from[V](value: V): Bounds[V]             = Bounds(gte = Some(value))
  def below[V](value: V): Bounds[V]            = Bounds(lt = Some(value))
  def between[V](from: V, until: V): Bounds[V] = Bounds(gte = Some(from), lt = Some(until))
