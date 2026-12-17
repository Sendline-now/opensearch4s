package opensearch4s.aggregations

import scala.NamedTuple.NamedTuple
import scala.annotation.publicInBinary

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.Query
import opensearch4s.json.JsonFields
import opensearch4s.internal.JsonOut.*
import opensearch4s.internal.QueryWriter

final class GroupAgg[E, S] private (body: (JsonWriter, String) => Unit, writeSubs: (JsonWriter, String) => Unit, subs: SubAggs[?, S]) extends Agg[E, Group[S]]:

  inline def aggregate[N <: Tuple, V <: Tuple](aggs: NamedTuple[N, V])(using Tuple.Union[V] <:< Agg[E, ?]): GroupAgg[E, NamedTuple[N, Results[V]]] =
    withSubs(SubAggs.of[E, N, V](aggs))

  def withSubs[T](aggs: SubAggs[E, T]): GroupAgg[E, T] = new GroupAgg(body, aggs.write, aggs)

  private[opensearch4s] def write(out: JsonWriter, prefix: String): Unit =
    out.obj {
      body(out, prefix)
      writeSubs(out, prefix)
    }

  private[opensearch4s] def read(in: JsonReader): Group[S] =
    val state = subs.reading
    var count = 0L

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "doc_count")
      then count = in.readLong()
      else if !subs.readInto(in, length, state)
      then in.skip()
    }

    Group(count, state.result[S])
  end read

object GroupAgg:
  private[opensearch4s] def filter[E](query: Query[E]): GroupAgg[E, NoAggs] =
    def body(out: JsonWriter, prefix: String): Unit =
      out.writeKey("filter")
      QueryWriter.write(out, query, prefix)

    new GroupAgg(body, (_, _) => (), SubAggs.empty[E])

  private[opensearch4s] def global[E]: GroupAgg[E, NoAggs] = new GroupAgg((out, _) => out.obj("global")(()), (_, _) => (), SubAggs.empty[E])

  @publicInBinary private[opensearch4s] def nested[E, B, S](path: String, subs: SubAggs[B, S]): GroupAgg[E, S] =
    def body(out: JsonWriter, prefix: String): Unit = out.obj("nested")(out.field("path", prefix + path))

    new GroupAgg(body, (out, prefix) => subs.write(out, s"$prefix$path."), subs)
