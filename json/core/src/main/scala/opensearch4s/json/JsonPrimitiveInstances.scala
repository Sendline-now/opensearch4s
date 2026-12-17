package opensearch4s.json

import java.util.UUID
import java.math.MathContext
import java.time.{Instant, LocalDate, LocalDateTime, OffsetDateTime}

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

private[json] trait JsonPrimitiveInstances:
  given string: JsonCodec[String]         = JsonCodec.instance(_.writeVal(_), _.readString(null))
  given boolean: JsonCodec[Boolean]       = JsonCodec.instance(_.writeVal(_), _.readBoolean())
  given byte: JsonCodec[Byte]             = JsonCodec.instance(_.writeVal(_), _.readByte())
  given short: JsonCodec[Short]           = JsonCodec.instance(_.writeVal(_), _.readShort())
  given int: JsonCodec[Int]               = JsonCodec.instance(_.writeVal(_), _.readInt())
  given long: JsonCodec[Long]             = JsonCodec.instance(_.writeVal(_), _.readLong())
  given float: JsonCodec[Float]           = JsonCodec.instance(_.writeVal(_), in => finite(in, in.readFloat())(_.isInfinite))
  given double: JsonCodec[Double]         = JsonCodec.instance(_.writeVal(_), in => finite(in, in.readDouble())(_.isInfinite))
  given bigInt: JsonCodec[BigInt]         = JsonCodec.instance(_.writeVal(_), _.readBigInt(null))
  given bigDecimal: JsonCodec[BigDecimal] = JsonCodec.instance(_.writeVal(_), exactDecimal)
  given uuid: JsonCodec[UUID]             = JsonCodec.instance(_.writeVal(_), _.readUUID(null))

  private def exactDecimal(in: JsonReader): BigDecimal =
    val read = in.readBigDecimal(null, MathContext.UNLIMITED, JsonReader.bigDecimalScaleLimit, JsonReader.bigDecimalDigitsLimit)
    new BigDecimal(read.bigDecimal, BigDecimal.defaultMathContext)

  private inline def finite[A](in: JsonReader, value: A)(inline isInfinite: A => Boolean): A =
    if isInfinite(value) then in.decodeError("the number is too large") else value

  given instant: JsonCodec[Instant]               = JsonCodec.instance(_.writeVal(_), _.readInstant(null))
  given localDate: JsonCodec[LocalDate]           = JsonCodec.instance(_.writeVal(_), _.readLocalDate(null))
  given localDateTime: JsonCodec[LocalDateTime]   = JsonCodec.instance(_.writeVal(_), _.readLocalDateTime(null))
  given offsetDateTime: JsonCodec[OffsetDateTime] = JsonCodec.instance(_.writeVal(_), _.readOffsetDateTime(null))
