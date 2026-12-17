package opensearch4s.internal

import scala.concurrent.duration.FiniteDuration

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.RawJson
import opensearch4s.{Query, Sort}
import opensearch4s.internal.JsonOut.*
import opensearch4s.aggregations.SubAggs
import opensearch4s.search.{Cursor, Highlight}

private[opensearch4s] final case class SearchSpec[E](
    query: Query[E],
    filter: Query[E],
    postFilter: Option[Query[E]],
    sorts: Vector[Sort[E]],
    limit: Option[Int],
    skip: Int,
    after: Option[Cursor],
    source: Option[List[String]],
    highlight: Option[Highlight[E]],
    total: Option[Boolean],
    minScore: Option[Double],
    versions: Boolean,
    allowPartial: Boolean,
    batchSize: Int,
    keepAlive: FiniteDuration,
    raw: Vector[(String, RawJson)],
):
  lazy val sortKey: Int = SortWriter.keyOf(sorts)

  def hasForeignCursor: Boolean = after.exists(_.sort != sortKey)

  def condition: Query[E] =
    (query, filter) match
      case (_, Query.MatchAll())     => query
      case (Query.MatchAll(), other) => Query.bool(filter = List(other))
      case _                         => query.filteredBy(filter)

  def write(out: JsonWriter, size: Option[Int], aggs: SubAggs[E, ?], scrolling: Boolean): Unit =
    out.obj {
      out.writeKey("query")
      QueryWriter.write(out, condition, "")
      postFilter.foreach { narrower =>
        out.writeKey("post_filter")
        QueryWriter.write(out, narrower, "")
      }
      size.foreach(out.field("size", _))
      if skip > 0 && !scrolling then out.field("from", skip)
      SortWriter.writeAll(out, if sorts.isEmpty && scrolling && query == Query.MatchAll() then Vector(Sort.IndexOrder()) else sorts, "")
      after.foreach(cursor => out.field("search_after", Encoded(cursor.values)))
      if !raw.exists(_._1 == "_source") then source.foreach(out.strings("_source", _))
      highlight.foreach(_.write(out))
      total.foreach(out.field("track_total_hits", _))
      minScore.foreach(out.field("min_score", _))
      if versions then out.field("seq_no_primary_term", true)
      aggs.write(out, "")
      raw.foreach((key, value) => out.field(key, Encoded(value)))
    }
  end write

private[opensearch4s] object SearchSpec:
  val DefaultBatch = 500

  val OwnKeys: Set[String] =
    Set("query", "post_filter", "size", "from", "sort", "search_after", "highlight", "track_total_hits", "min_score", "seq_no_primary_term", "aggs", "aggregations")

  def of[E](query: Query[E], keepAlive: FiniteDuration): SearchSpec[E] =
    SearchSpec(
      query = query,
      filter = Query.MatchAll(),
      postFilter = None,
      sorts = Vector.empty,
      limit = None,
      skip = 0,
      after = None,
      source = None,
      highlight = None,
      total = None,
      minScore = None,
      versions = false,
      allowPartial = false,
      batchSize = DefaultBatch,
      keepAlive = keepAlive,
      raw = Vector.empty,
    )
