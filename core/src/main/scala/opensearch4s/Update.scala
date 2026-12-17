package opensearch4s

import scala.annotation.{publicInBinary, unused}

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.JsonCodec
import opensearch4s.internal.{Change, Encoded, Sum, UpdateWriter}
import opensearch4s.fields.{FieldMacro, FractionalType, NumericType, ScalarOf}

final class Update[A] private (@publicInBinary private[opensearch4s] val codec: JsonCodec[A], private[opensearch4s] val changes: Vector[Change]):

  inline def set[C, V](inline select: A => C, value: V)(using fits: Assignable[V, C], codecOfField: JsonCodec[C]): Update[A] =
    addSet(FieldMacro.path(select, codec), value)

  inline def unset[C](inline select: A => Option[C]): Update[A] = addUnset(FieldMacro.path(select, codec))

  inline def increment[C, N, V](inline select: A => C, by: V)(using
      ScalarOf[C, N]
  )(using Update.Number[N], Assignable[V, N], JsonCodec[N]): Update[A] = addIncrement(FieldMacro.path(select, codec), by)

  inline def append[C[x] <: Iterable[x], B, V](inline select: A => C[B], value: V)(using Assignable[V, B], JsonCodec[B]): Update[A] =
    addAppend(FieldMacro.path(select, codec), value)

  inline def remove[C[x] <: Iterable[x], B, V](inline select: A => C[B], value: V)(using Assignable[V, B], JsonCodec[B]): Update[A] =
    addRemove(FieldMacro.path(select, codec), value)

  @publicInBinary private[opensearch4s] def addSet[C, V](path: List[String], value: V)(using fits: Assignable[V, C], codecOfField: JsonCodec[C]): Update[A] =
    add(Change.Set(path, Encoded(fits(value))))

  @publicInBinary private[opensearch4s] def addUnset(path: List[String]): Update[A] = add(Change.Unset(path))

  @publicInBinary private[opensearch4s] def addIncrement[N, V](path: List[String], by: V)(using
      number: Update.Number[N],
      fits: Assignable[V, N],
      numbers: JsonCodec[N],
  ): Update[A] = add(Change.Increment(path, Encoded(fits(by)), number.sum))

  @publicInBinary private[opensearch4s] def addAppend[B, V](path: List[String], value: V)(using fits: Assignable[V, B], elements: JsonCodec[B]): Update[A] =
    add(Change.Append(path, Encoded(fits(value))))

  @publicInBinary private[opensearch4s] def addRemove[B, V](path: List[String], value: V)(using fits: Assignable[V, B], elements: JsonCodec[B]): Update[A] =
    add(Change.Remove(path, Encoded(fits(value))))

  private def add(change: Change): Update[A] = new Update(codec, changes :+ change)

  private[opensearch4s] def write(out: JsonWriter): Unit = UpdateWriter.write(out, changes)

  private[opensearch4s] def writeScript(out: JsonWriter): Unit = UpdateWriter.writeScript(out, changes)

object Update:
  def of[A](using codec: JsonCodec[A]): Update[A] = new Update(codec, Vector.empty)

  def script[A](script: Script)(using codec: JsonCodec[A]): Update[A] = new Update(codec, Vector(Change.Run(script)))

  @annotation.implicitNotFound("${V} is not a number, so it cannot be incremented")
  final class Number[V] private[Update] (private[opensearch4s] val sum: Sum)

  object Number extends DecimalNumbers:
    given numeric: [V] => (of: NumericType[V]) => Number[V] = new Number(Sum.of(of.mapping))

  sealed trait DecimalNumbers:
    given decimal: [V] => (@unused of: FractionalType[V]) => Number[V] = new Number(Sum.Decimal)
