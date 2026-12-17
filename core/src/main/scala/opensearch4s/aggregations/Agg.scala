package opensearch4s.aggregations

import scala.NamedTuple.NamedTuple

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.search.Hit
import opensearch4s.json.RawJson
import opensearch4s.internal.JsonOut.*
import opensearch4s.{Fields, Query, Sort}
import opensearch4s.internal.{Encoded, HitsReader, SortWriter}

trait Agg[E, R]:
  private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit
  private[opensearch4s] def read(in: JsonReader): R

type Results[V <: Tuple] <: Tuple = V match
  case EmptyTuple        => EmptyTuple
  case Agg[e, r] *: tail => r *: Results[tail]

type NoAggs = NamedTuple[EmptyTuple, EmptyTuple]

object Agg:
  def filter[E](query: Query[E]): GroupAgg[E, NoAggs] = GroupAgg.filter(query)

  def global[E]: GroupAgg[E, NoAggs] = GroupAgg.global

  def topHits[E](from: Fields[E], size: Int = 3, sort: List[Sort[E]] = Nil): Agg[E, List[Hit[E]]] =
    val sorts   = sort.toVector
    val sortKey = SortWriter.keyOf(sorts)

    new Agg[E, List[Hit[E]]]:
      private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit =
        out.obj {
          out.obj("top_hits") {
            out.field("size", size)
            SortWriter.writeAll(out, sorts, prefix)
          }
        }

      private[opensearch4s] def read(in: JsonReader): List[Hit[E]] = HitsReader.topHits(in, sortKey)(using from.fieldsCodec)
  end topHits

  def raw[E](json: RawJson): Agg[E, RawJson] =
    new Agg[E, RawJson]:
      private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit = Encoded(json).write(out)
      private[opensearch4s] def read(in: JsonReader): RawJson                = RawJson.codec.decode(in)
