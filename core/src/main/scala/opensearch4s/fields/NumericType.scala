package opensearch4s.fields

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

@annotation.implicitNotFound(
  "${V} has no OpenSearch number type of its own. A BigDecimal is stored with field.scaledFloat(_.price, 100); " +
    "a wrapper over a number takes a given such as `given NumericType[Cents] = NumericType[Long].as[Cents]`"
)
trait NumericType[V]:
  def mapping: String

  def as[W]: NumericType[W] = NumericType.of(mapping)

object NumericType:
  inline def apply[V](using instance: NumericType[V]): NumericType[V] = instance

  def of[V](name: String): NumericType[V] =
    new NumericType[V]:
      def mapping: String = name

  given byte: NumericType[Byte]     = of("byte")
  given short: NumericType[Short]   = of("short")
  given int: NumericType[Int]       = of("integer")
  given long: NumericType[Long]     = of("long")
  given float: NumericType[Float]   = of("float")
  given double: NumericType[Double] = of("double")

@annotation.implicitNotFound(
  "field.scaledFloat stores a number with a fraction, and ${V} is neither Float, Double nor BigDecimal; " +
    "a wrapper over one takes a given such as `given FractionalType[Money] = FractionalType[BigDecimal].as[Money]`"
)
trait FractionalType[V]:
  def as[W]: FractionalType[W] = FractionalType.of

object FractionalType:
  inline def apply[V](using instance: FractionalType[V]): FractionalType[V] = instance

  def of[V]: FractionalType[V] = new FractionalType[V] {}

  given float: FractionalType[Float]           = of
  given double: FractionalType[Double]         = of
  given bigDecimal: FractionalType[BigDecimal] = of

private[opensearch4s] type BucketKey[V] = JsonReader => V
