package opensearch4s.aggregations

import java.time.{Instant, ZoneOffset}

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.fields.DateType
import opensearch4s.json.JsonFields
import opensearch4s.internal.JsonOut.*

private[opensearch4s] final class MetricAgg[E, R] private (kind: String, path: String, params: JsonWriter => Unit, decode: JsonReader => R) extends Agg[E, R]:
  private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit =
    out.obj {
      out.obj(kind) {
        out.field("field", prefix + path)
        params(out)
      }
    }

  private[opensearch4s] def read(in: JsonReader): R = decode(in)

private[opensearch4s] object MetricAgg:

  def count[E](kind: String, path: String): Agg[E, Long] = plain(kind, path, readValue(_)(_.readLong()).getOrElse(0L))

  def value[E](kind: String, path: String): Agg[E, Option[Double]] = plain(kind, path, readValue(_)(_.readDouble()))

  def total[E](kind: String, path: String): Agg[E, Double] = plain(kind, path, readValue(_)(_.readDouble()).getOrElse(0.0))

  def date[E, V](kind: String, path: String, dates: DateType[V]): Agg[E, Option[V]] =
    plain(kind, path, in => readValue(in)(_.readDouble()).map(millis => dates.fromInstant(Instant.ofEpochMilli(millis.toLong), ZoneOffset.UTC)))

  def stats[E](path: String): Agg[E, Stats] = plain("stats", path, readStats)

  def percentiles[E](path: String, percents: Vector[Double]): Agg[E, Percentiles] =
    new MetricAgg("percentiles", path, out => out.arr("percents")(percents.foreach(out.writeVal(_))), readPercentiles)

  private def plain[E, R](kind: String, path: String, decode: JsonReader => R): Agg[E, R] = new MetricAgg(kind, path, _ => (), decode)

  private def readValue[V](in: JsonReader)(read: JsonReader => V): Option[V] =
    var value = Option.empty[V]
    JsonFields.foreach(in)(length => if in.isCharBufEqualsTo(length, "value") then value = JsonFields.nullable(in)(read) else in.skip())
    value

  private def readStats(in: JsonReader): Stats =
    var stats = Stats(0, None, None, None, 0)

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "count") then stats = stats.copy(count = in.readLong())
      else if in.isCharBufEqualsTo(length, "min") then stats = stats.copy(min = JsonFields.nullable(in)(_.readDouble()))
      else if in.isCharBufEqualsTo(length, "max") then stats = stats.copy(max = JsonFields.nullable(in)(_.readDouble()))
      else if in.isCharBufEqualsTo(length, "avg") then stats = stats.copy(avg = JsonFields.nullable(in)(_.readDouble()))
      else if in.isCharBufEqualsTo(length, "sum") then stats = stats.copy(sum = JsonFields.nullable(in)(_.readDouble()).getOrElse(0.0))
      else in.skip()
    }

    stats
  end readStats

  private def readPercentiles(in: JsonReader): Percentiles =
    val values = List.newBuilder[(Double, Option[Double])]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "values")
      then
        JsonFields.foreachKey(in) { raw =>
          raw.toDoubleOption match
            case Some(percent) => values.addOne((percent, JsonFields.nullable(in)(_.readDouble()))): Unit
            case None          => in.skip()
        }
      else in.skip()
    }

    Percentiles(values.result())
  end readPercentiles
