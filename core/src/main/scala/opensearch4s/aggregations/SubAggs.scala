package opensearch4s.aggregations

import scala.NamedTuple.NamedTuple
import scala.annotation.publicInBinary
import scala.compiletime.constValueTuple

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.internal.JsonOut.*
import opensearch4s.json.{JsonError, JsonFields}

final class SubAggs[E, S] private (names: Array[String], aggs: Array[Agg[E, Any]]):
  private[opensearch4s] def isEmpty: Boolean = names.isEmpty

  private[opensearch4s] def contains(name: String): Boolean = names.contains(name)

  private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit =
    if names.nonEmpty
    then
      out.obj("aggs") {
        names.indices.foreach { i =>
          out.writeKey(names(i))
          aggs(i).write(out, prefix)
        }
      }

  private[opensearch4s] def reading: SubAggs.Reading = SubAggs.Reading(names, new Array[Any](names.length), new Array[Boolean](names.length))

  private[opensearch4s] def readInto(in: JsonReader, keyLength: Int, reading: SubAggs.Reading): Boolean =
    var i     = 0
    var found = false

    while !found && i < names.length
    do
      if in.isCharBufEqualsTo(keyLength, names(i))
      then
        reading.values(i) = JsonError.under(names(i))(aggs(i).read(in))
        reading.seen(i) = true
        found = true
      i += 1
    end while

    found
  end readInto

  private[opensearch4s] def readObject(in: JsonReader): S =
    val state = reading
    JsonFields.foreach(in)(length => if !readInto(in, length, state) then in.skip())
    state.result[S]

object SubAggs:
  private val Reserved = Set("key", "key_as_string", "doc_count", "from", "to", "from_as_string", "to_as_string", "doc_count_error_upper_bound")

  inline def of[E, N <: Tuple, V <: Tuple](aggs: NamedTuple[N, V]): SubAggs[E, NamedTuple[N, Results[V]]] =
    build(constValueTuple[N].toArray.map(_.asInstanceOf[String]), aggs.asInstanceOf[Tuple].toArray.map(_.asInstanceOf[Agg[E, Any]]))

  def empty[E]: SubAggs[E, NoAggs] = new SubAggs(Array.empty, Array.empty)

  @publicInBinary private[aggregations] def build[E, S](names: Array[String], aggs: Array[Agg[E, Any]]): SubAggs[E, S] =
    names.find(Reserved).foreach { name =>
      throw IllegalArgumentException(s"OpenSearch puts '$name' into every bucket itself, so the aggregation needs another name")
    }
    new SubAggs(names, aggs)

  private[opensearch4s] final class Reading(names: Array[String], val values: Array[Any], val seen: Array[Boolean]):
    def result[S]: S =
      val absent = seen.indexOf(false)
      if absent >= 0 then throw JsonError.missing(names(absent))
      Tuple.fromArray(values).asInstanceOf[S]
