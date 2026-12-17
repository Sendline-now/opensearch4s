package opensearch4s.aggregations

import java.time.{Instant, ZoneId}

import scala.NamedTuple.NamedTuple

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.internal.Encoded
import opensearch4s.internal.JsonOut.*
import opensearch4s.json.{JsonError, JsonFields}
import opensearch4s.fields.{Bounds, BucketKey, DateType}

final class BucketsAgg[E, K, S] private (body: (JsonWriter, String) => Unit, order: Option[BucketOrder], readKey: BucketKey[K], subs: SubAggs[E, S])
    extends Agg[E, Buckets[K, S]]:

  inline def aggregate[N <: Tuple, V <: Tuple](aggs: NamedTuple[N, V])(using Tuple.Union[V] <:< Agg[E, ?]): BucketsAgg[E, K, NamedTuple[N, Results[V]]] =
    withSubs(SubAggs.of[E, N, V](aggs))

  def withSubs[T](aggs: SubAggs[E, T]): BucketsAgg[E, K, T] = new BucketsAgg(body, order, readKey, aggs)

  private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit =
    order.foreach {
      case BucketOrder.By(name, _) =>
        val root = name.takeWhile(character => character != '.' && character != '>')
        if !subs.contains(root) then throw IllegalArgumentException(s"the buckets are ordered by '$name', which is not one of their aggregations")
      case _                       => ()
    }

    out.obj {
      body(out, prefix)
      subs.write(out, prefix)
    }
  end write

  private[opensearch4s] def read(in: JsonReader): Buckets[K, S] =
    val buckets = List.newBuilder[Bucket[K, S]]
    var other   = 0L

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "buckets")
      then JsonFields.foreachElement(in)(buckets.addOne(readBucket(in)): Unit)
      else if in.isCharBufEqualsTo(length, "sum_other_doc_count")
      then other = in.readLong()
      else in.skip()
    }

    Buckets(buckets.result(), other)
  end read

  private def readBucket(in: JsonReader): Bucket[K, S] =
    val state = subs.reading
    var key   = Option.empty[K]
    var count = 0L

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "key")
      then key = Some(JsonError.under("key")(readKey(in)))
      else if in.isCharBufEqualsTo(length, "doc_count")
      then count = in.readLong()
      else if !subs.readInto(in, length, state)
      then in.skip()
    }

    Bucket(key.getOrElse(throw JsonError.missing("key")), count, state.result[S])
  end readBucket

private[opensearch4s] object BucketsAgg:

  def terms[E, K](path: String, size: Int, order: BucketOrder, minDocCount: Int, readKey: BucketKey[K]): BucketsAgg[E, K, NoAggs] =
    def body(out: JsonWriter, prefix: String): Unit =
      val (by, direction) = order.rendered

      out.obj("terms") {
        out.field("field", prefix + path)
        out.field("size", size)
        if minDocCount != 1 then out.field("min_doc_count", minDocCount)
        if order != BucketOrder.CountDescending then out.obj("order")(out.field(by, direction))
      }
    end body

    new BucketsAgg(body, Some(order), readKey, SubAggs.empty)
  end terms

  def histogram[E](path: String, interval: Double, minDocCount: Int): BucketsAgg[E, Double, NoAggs] =
    def body(out: JsonWriter, prefix: String): Unit =
      out.obj("histogram") {
        out.field("field", prefix + path)
        out.field("interval", interval)
        out.field("min_doc_count", minDocCount)
      }

    new BucketsAgg(body, None, _.readDouble(), SubAggs.empty)
  end histogram

  def dateHistogram[E, K](path: String, interval: DateInterval, zone: ZoneId, minDocCount: Int, dates: DateType[K]): BucketsAgg[E, K, NoAggs] =
    def body(out: JsonWriter, prefix: String): Unit =
      val (kind, every) = interval.rendered

      out.obj("date_histogram") {
        out.field("field", prefix + path)
        out.field(kind, every)
        out.field("time_zone", zone.getId)
        out.field("min_doc_count", minDocCount)
      }
    end body

    new BucketsAgg(body, None, in => dates.fromInstant(Instant.ofEpochMilli(in.readLong()), zone), SubAggs.empty)
  end dateHistogram

  def ranges[E](kind: String, path: String, named: Vector[(String, Bounds[Encoded])]): BucketsAgg[E, String, NoAggs] =
    named.foreach { (name, bounds) =>
      require(bounds.gt.isEmpty && bounds.lte.isEmpty, s"the range '$name' needs an inclusive start and an exclusive end, the only kind OpenSearch buckets by")
    }

    def body(out: JsonWriter, prefix: String): Unit =
      out.obj(kind) {
        out.field("field", prefix + path)
        out.arr("ranges") {
          named.foreach { (name, bounds) =>
            out.obj {
              out.field("key", name)
              bounds.gte.foreach(out.field("from", _))
              bounds.lt.foreach(out.field("to", _))
            }
          }
        }
      }

    new BucketsAgg(body, None, _.readString(null), SubAggs.empty)
  end ranges
