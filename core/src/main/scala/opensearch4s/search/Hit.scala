package opensearch4s.search

import opensearch4s.json.RawJson
import opensearch4s.fields.Field
import opensearch4s.results.DocumentVersion

final case class Hit[A] private[opensearch4s] (
    id: String,
    index: String,
    score: Option[Double],
    document: A,
    version: Option[DocumentVersion] = None,
    cursor: Option[Cursor] = None,
    highlights: Map[String, List[String]] = Map.empty,
    matchedQueries: List[String] = Nil,
    raw: Map[String, RawJson] = Map.empty,
):
  def highlight(field: Field[?, String]): List[String] = highlights.getOrElse(field.path, Nil)

  def versioned: Option[opensearch4s.results.Versioned[A]] = version.map(opensearch4s.results.Versioned(document, _))

final case class Total private[opensearch4s] (value: Long, isExact: Boolean)

final case class SearchResult[A, R] private[opensearch4s] (
    hits: List[Hit[A]],
    total: Option[Total],
    maxScore: Option[Double],
    aggs: R,
    tookMillis: Long,
    isPartial: Boolean,
    raw: Map[String, RawJson] = Map.empty
):
  def documents: List[A] = hits.map(_.document)

  def nextCursor: Option[Cursor] = hits.lastOption.flatMap(_.cursor)
