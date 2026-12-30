package opensearch4s.internal

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration

import opensearch4s.internal.JsonOut.*
import opensearch4s.aggregations.{NoAggs, SubAggs}
import opensearch4s.json.{JsonCodec, JsonError, RawJson}
import opensearch4s.http.{HttpMethod, HttpRequest, HttpResponse, Repeat}
import opensearch4s.{Effect, OpenSearchError, Query, Sort, StreamBridge, Streamable}
import opensearch4s.search.{Cursor, Highlight, Hit, SearchQuery, SearchResult, View}

private[opensearch4s] final class SearchQueryImpl[F[*], S[*], E, A, R](
    calls: Calls[F],
    target: IndexTarget,
    spec: SearchSpec[E],
    aggs: SubAggs[E, R],
    entity: JsonCodec[E],
    codec: JsonCodec[A],
)(using F: Effect[F], bridge: StreamBridge[F, S])
    extends SearchQuery[F, S, E, A, R]:

  private def having(changed: SearchSpec[E]): SearchQuery[F, S, E, A, R] = SearchQueryImpl(calls, target, changed, aggs, entity, codec)

  def filter(condition: Query[E]): SearchQuery[F, S, E, A, R]          = having(spec.copy(filter = spec.filter && condition))
  def sort(first: Sort[E], rest: Sort[E]*): SearchQuery[F, S, E, A, R] = having(spec.copy(sorts = first +: rest.toVector))
  def sort(by: Iterable[Sort[E]]): SearchQuery[F, S, E, A, R]          = having(spec.copy(sorts = by.toVector))
  def after(cursor: Cursor): SearchQuery[F, S, E, A, R]                = after(Some(cursor))
  def after(cursor: Option[Cursor]): SearchQuery[F, S, E, A, R]        = having(spec.copy(after = cursor))
  def minScore(score: Double): SearchQuery[F, S, E, A, R]              = having(spec.copy(minScore = Some(score)))
  def highlight(fields: Highlight[E]): SearchQuery[F, S, E, A, R]      = having(spec.copy(highlight = Some(fields)))
  def countingAll: SearchQuery[F, S, E, A, R]                          = having(spec.copy(total = Some(true)))
  def withoutTotal: SearchQuery[F, S, E, A, R]                         = having(spec.copy(total = Some(false)))
  def withVersions: SearchQuery[F, S, E, A, R]                         = having(spec.copy(versions = true))
  def allowPartialResults: SearchQuery[F, S, E, A, R]                  = having(spec.copy(allowPartial = true))
  def keepAlive(duration: FiniteDuration): SearchQuery[F, S, E, A, R]  = having(spec.copy(keepAlive = duration))

  def postFilter(condition: Query[E]): SearchQuery[F, S, E, A, R] = having(spec.copy(postFilter = Some(spec.postFilter.fold(condition)(_ && condition))))

  def withRaw(key: String, value: RawJson): SearchQuery[F, S, E, A, R] =
    require(!SearchSpec.OwnKeys(key), s"'$key' is written by the search itself")
    having(spec.copy(raw = spec.raw.filterNot(_._1 == key) :+ (key, value)))

  def limit(size: Int): SearchQuery[F, S, E, A, R] =
    require(size >= 0, s"a limit is not negative: $size")
    having(spec.copy(limit = Some(size)))

  def skip(count: Int): SearchQuery[F, S, E, A, R] =
    require(count >= 0, s"a skip is not negative: $count")
    having(spec.copy(skip = count))

  def batchSize(documents: Int): SearchQuery[F, S, E, A, R] =
    require(documents > 0, s"a batch holds at least one document: $documents")
    having(spec.copy(batchSize = documents))

  def withView[B](view: View[E, B]): SearchQuery[F, S, E, B, R] =
    val viewed = view.codec(entity)
    reading(viewed, Some(viewed.fieldNames))

  def withRawDocuments: SearchQuery[F, S, E, RawJson, R] = reading(RawJson.codec, spec.source)

  def withDecodingErrors: SearchQuery[F, S, E, Either[JsonError, A], R] = reading(SearchReader.attempting(codec), spec.source)

  private def reading[B](documents: JsonCodec[B], source: Option[List[String]]): SearchQuery[F, S, E, B, R] =
    SearchQueryImpl(calls, target, spec.copy(source = source), aggs, entity, documents)

  def withAggs[T](added: SubAggs[E, T]): SearchQuery[F, S, E, A, T] = SearchQueryImpl(calls, target, spec, added, entity, codec)

  def body: RawJson = RawJson.written(spec.write(_, spec.limit, aggs, scrolling = false))

  def run: F[SearchResult[A, R]] = resultOf(spec.limit)

  def documents: F[List[A]] = F.map(ask(spec.limit, SubAggs.empty))(_.hits.hits.map(_.document))

  def first: F[Option[A]] = F.map(ask(Some(1), SubAggs.empty))(_.hits.hits.headOption.map(_.document))

  def aggregations: F[R] = F.map(resultOf(Some(0)))(_.aggs)

  def count: F[Long] =
    val counted = spec.postFilter.fold(spec.condition)(spec.condition.filteredBy)

    val request = target
      .read(HttpMethod.Post, "_count")
      .withParams(spec.minScore.map(score => ("min_score", score.toString)).toVector)
      .writing { out =>
        out.obj {
          out.writeKey("query")
          QueryWriter.write(out, counted, "")
        }
      }

    F.flatMap(calls.read(request)(SearchReader.readCount)) { (counted, shards) =>
      if shards.isPartial && !spec.allowPartial
      then F.raiseError(OpenSearchError.PartialResults(timedOut = false, shards.reason))
      else F.pure(counted)
    }
  end count

  def stream(using Streamable[S, A]): S[A] = traverse(_.document)

  def streamHits(using Streamable[S, Hit[A]]): S[Hit[A]] = traverse(identity)

  private def resultOf(size: Option[Int]): F[SearchResult[A, R]] =
    F.map(ask(size, aggs)) { answer =>
      SearchResult(
        hits = answer.hits.hits,
        total = answer.hits.total,
        maxScore = answer.hits.maxScore,
        aggs = answer.aggs.getOrElse(throw OpenSearchError.DecodingFailed(s"POST /${target.name}/_search", JsonError.missing("aggregations"))),
        tookMillis = answer.took,
        isPartial = answer.isPartial,
        raw = answer.raw,
      )
    }

  private def ask[T](size: Option[Int], wanted: SubAggs[E, T]): F[SearchAnswer[A, T]] =
    if spec.hasForeignCursor
    then F.raiseError(OpenSearchError.CursorMismatch())
    else if spec.after.isDefined && spec.skip > 0
    then F.raiseError(IllegalArgumentException("a search after a cursor starts at the cursor, so it cannot skip documents as well"))
    else
      val request = target
        .read(HttpMethod.Post, "_search")
        .withParam("allow_partial_search_results", spec.allowPartial.toString)
        .writing(spec.write(_, size, wanted, scrolling = false))

      F.map(calls.read(request)(SearchReader.read(_, wanted, spec.sortKey)(using codec)))(whole)

  private def whole[T](answer: SearchAnswer[A, T]): SearchAnswer[A, T] = if answer.isPartial && !spec.allowPartial then throw answer.partialError else answer

  private def traverse[B](pick: Hit[A] => B)(using Streamable[S, B]): S[B] =
    bridge.unfoldChunks(F.delay(Traversal()))((traversal, _) => F.suspend(release(traversal))) { traversal =>
      F.suspend(F.map(next(traversal))(_.map(_.view.map(pick).toVector)))
    }

  private def next(traversal: Traversal): F[Option[List[Hit[A]]]] =
    if traversal.isOver
    then F.pure(None)
    else if spec.limit.exists(_ <= spec.batchSize)
    then
      traversal.isOver = true
      F.map(ask(spec.limit, SubAggs.empty))(answer => Some(answer.hits.hits))
    else if spec.after.isDefined
    then F.raiseError(IllegalArgumentException("a stream reads from the start; a search after a cursor is read page by page, with a limit of at most the batch size"))
    else
      F.map(pageAfter(traversal)) { answer =>
        val found = answer.hits.hits
        val page  = found.drop(traversal.toSkip)
        val kept  = traversal.toRead.fold(page)(page.take)

        traversal.toSkip = math.max(0, traversal.toSkip - found.size)
        traversal.toRead = traversal.toRead.map(_ - kept.size)
        traversal.isOver = found.size < spec.batchSize || traversal.toRead.contains(0)
        Some(kept)
      }

  private def pageAfter(traversal: Traversal): F[SearchAnswer[A, NoAggs]] =
    traversal.scrollId match
      case None           => calls.respondToEnd(firstPage)(traversal.opened)(pageOf)
      case Some(scrollId) =>
        calls.respond(nextPage(scrollId)) { (request, response) =>
          traversal.opened(response)
          pageOf(request, response)
        }

  private def pageOf(request: HttpRequest, response: HttpResponse): SearchAnswer[A, NoAggs] =
    if response.isSuccess
    then whole(Calls.decoded(request, response)(SearchReader.read(_, SubAggs.empty, spec.sortKey)(using codec)))
    else throw Calls.rejection(response)
  end pageOf

  private def firstPage: HttpRequest =
    target
      .read(HttpMethod.Post, "_search")
      .withParam("scroll", keptAlive)
      .withParam("allow_partial_search_results", spec.allowPartial.toString)
      .writing(spec.copy(total = None).write(_, Some(spec.batchSize), SubAggs.empty, scrolling = true))

  private def nextPage(scrollId: String): HttpRequest =
    HttpRequest(HttpMethod.Post, "_search", "scroll").withTimeout(target.timeout).writing { out =>
      out.obj {
        out.field("scroll", keptAlive)
        out.field("scroll_id", scrollId)
      }
    }

  private def release(traversal: Traversal): F[Unit] =
    traversal.release() match
      case None           => F.unit
      case Some(scrollId) => F.handleErrorWith(F.void(calls.raw(closing(scrollId))))(_ => F.unit)

  private def closing(scrollId: String): HttpRequest =
    HttpRequest(HttpMethod.Delete, "_search", "scroll").urgent
      .withRepeat(Repeat.WhenRefused)
      .withTimeout(Some(SearchQueryImpl.LongestClosing.min(target.timeout.getOrElse(calls.requestTimeout))))
      .writing(out => out.obj(out.strings("scroll_id", List(scrollId))))

  private def keptAlive: String = s"${spec.keepAlive.toMillis}ms"

  private final class Traversal:
    private val unclosed = AtomicReference(Option.empty[String])

    @volatile private var isReleased = false

    @volatile var isOver: Boolean     = false
    @volatile var toSkip: Int         = spec.skip
    @volatile var toRead: Option[Int] = spec.limit

    def scrollId: Option[String] = unclosed.get

    def opened(response: HttpResponse): Unit =
      SearchReader.scrollIdOf(response.body).foreach { scrollId =>
        unclosed.set(Some(scrollId))
        if isReleased then unclosed.getAndSet(None).foreach(late => calls.forget(closing(late)))
      }

    def release(): Option[String] =
      isReleased = true
      unclosed.getAndSet(None)
  end Traversal

private[opensearch4s] object SearchQueryImpl:
  private val LongestClosing = FiniteDuration(3, TimeUnit.SECONDS)
