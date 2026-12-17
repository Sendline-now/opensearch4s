package opensearch4s.search

import scala.NamedTuple.NamedTuple
import scala.concurrent.duration.FiniteDuration

import opensearch4s.fields.Field
import opensearch4s.json.{JsonError, RawJson}
import opensearch4s.{Query, Sort, Streamable}
import opensearch4s.aggregations.{Agg, Results, SubAggs}

trait SearchQuery[F[*], S[*], E, A, R]:
  def filter(condition: Query[E]): SearchQuery[F, S, E, A, R]
  def postFilter(condition: Query[E]): SearchQuery[F, S, E, A, R]
  def sort(first: Sort[E], rest: Sort[E]*): SearchQuery[F, S, E, A, R]
  def sort(by: Iterable[Sort[E]]): SearchQuery[F, S, E, A, R]
  def limit(size: Int): SearchQuery[F, S, E, A, R]
  def skip(count: Int): SearchQuery[F, S, E, A, R]
  def after(cursor: Cursor): SearchQuery[F, S, E, A, R]
  def after(cursor: Option[Cursor]): SearchQuery[F, S, E, A, R]
  def minScore(score: Double): SearchQuery[F, S, E, A, R]
  def highlight(fields: Highlight[E]): SearchQuery[F, S, E, A, R]

  final def highlight(first: Field[E, String], rest: Field[E, String]*): SearchQuery[F, S, E, A, R] = highlight(Highlight.of(first, rest*))

  def countingAll: SearchQuery[F, S, E, A, R]
  def withoutTotal: SearchQuery[F, S, E, A, R]
  def withVersions: SearchQuery[F, S, E, A, R]
  def allowPartialResults: SearchQuery[F, S, E, A, R]
  def batchSize(documents: Int): SearchQuery[F, S, E, A, R]
  def keepAlive(duration: FiniteDuration): SearchQuery[F, S, E, A, R]

  def withRaw(key: String, value: RawJson): SearchQuery[F, S, E, A, R]

  inline def selectAs[B]: SearchQuery[F, S, E, B, R] = withView(View.derived[E, B])

  def withView[B](view: View[E, B]): SearchQuery[F, S, E, B, R]
  def withRawDocuments: SearchQuery[F, S, E, RawJson, R]
  def withDecodingErrors: SearchQuery[F, S, E, Either[JsonError, A], R]

  inline def aggregate[N <: Tuple, V <: Tuple](aggs: NamedTuple[N, V])(using Tuple.Union[V] <:< Agg[E, ?]): SearchQuery[F, S, E, A, NamedTuple[N, Results[V]]] =
    withAggs(SubAggs.of[E, N, V](aggs))

  def withAggs[T](aggs: SubAggs[E, T]): SearchQuery[F, S, E, A, T]

  def run: F[SearchResult[A, R]]
  def documents: F[List[A]]
  def first: F[Option[A]]
  def aggregations: F[R]
  def count: F[Long]
  def stream(using Streamable[S, A]): S[A]
  def streamHits(using Streamable[S, Hit[A]]): S[Hit[A]]

  def body: RawJson
