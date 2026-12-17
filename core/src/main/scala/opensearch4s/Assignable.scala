package opensearch4s

@annotation.implicitNotFound("a field that holds ${C} does not take ${V}")
sealed trait Assignable[V, C]:
  private[opensearch4s] def apply(value: V): C

sealed trait AssignableInside:
  given option: [V, C] => (inner: Assignable[V, C]) => Assignable[V, Option[C]] = Assignable.by(value => Some(inner(value)))

  given emptyMap: [K, V] => Assignable[Map[Nothing, Nothing], Map[K, V]] = Assignable.by(_ => Map.empty)
  given emptySet: [A] => Assignable[Set[Nothing], Set[A]]                = Assignable.by(_ => Set.empty)

object Assignable extends AssignableInside:
  private[opensearch4s] def by[V, C](convert: V => C): Assignable[V, C] =
    new Assignable[V, C]:
      private[opensearch4s] def apply(value: V): C = convert(value)

  given same: [C, V <: C] => Assignable[V, C] = by(value => value)

  given intToLong: Assignable[Int, Long]                = by(_.toLong)
  given intToFloat: Assignable[Int, Float]              = by(_.toFloat)
  given intToDouble: Assignable[Int, Double]            = by(_.toDouble)
  given intToDecimal: Assignable[Int, BigDecimal]       = by(BigDecimal(_))
  given longToDecimal: Assignable[Long, BigDecimal]     = by(BigDecimal(_))
  given floatToDouble: Assignable[Float, Double]        = by(_.toDouble)
  given doubleToDecimal: Assignable[Double, BigDecimal] = by(BigDecimal(_))
