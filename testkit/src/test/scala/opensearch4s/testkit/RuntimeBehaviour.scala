package opensearch4s.testkit

import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{CompletableFuture, CountDownLatch}

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers

import opensearch4s.testkit.ProtocolSpec.{Book, Books, Dune, Retries}
import opensearch4s.http.{HttpBackend, HttpMethod, HttpRequest, HttpResponse}
import opensearch4s.{ClientSettings, Effect, OpenSearchClient, OpenSearchError, OpenSearchIndex, StreamBridge, Streamable}

abstract class RuntimeBehaviour[F[*], S[*]](name: String)(using F: Effect[F], bridge: StreamBridge[F, S], books: Streamable[S, Book])
    extends AnyWordSpec, Matchers, Eventually:

  def run[A](fa: F[A]): A
  def collect(stream: S[Book]): F[List[Book]]
  def take(stream: S[Book], count: Int): F[List[Book]]
  def streamOf(books: List[Book]): S[Book]
  def cancelOnce(fa: F[List[Book]])(ready: => Boolean): Unit

  given PatienceConfig = PatienceConfig(timeout = org.scalatest.time.Span(5, org.scalatest.time.Seconds))

  protected def booksOf(backend: FakeBackend, settings: ClientSettings = FakeBackend.Settings): OpenSearchIndex[F, S, Book, String] =
    OpenSearchClient.fromBackend[F, S](settings, backend).index(Books)

  private def paging(pages: Int): (FakeBackend, AtomicInteger) =
    val served  = AtomicInteger(0)
    val backend = FakeBackend.answering {
      case request if request.method == HttpMethod.Delete => Answer.ok("{}")
      case _                                              => if served.incrementAndGet() <= pages then Answer.scrolled("s")(Dune) else Answer.scrolled("s")()
    }
    (backend, served)
  end paging

  s"The $name runtime" should {

    "send nothing until the effect runs, and send again each time it does" in {
      val backend = FakeBackend.answering { case _ => Answer.hits(Dune) }
      val search  = booksOf(backend).search.documents
      backend.requests shouldBe Nil
      run(search) shouldBe List(Book("1", "Dune", 1965))
      run(search)
      backend.requests should have size 2
    }

    "raise an OpenSearchError as it is, and let it be handled" in {
      val search = booksOf(FakeBackend.answering { case _ => Answer.error(404, "index_not_found_exception", "x") }).search.documents
      an[OpenSearchError.IndexNotFound] should be thrownBy run(search)
      run(F.handleErrorWith(search)(_ => F.pure(Nil))) shouldBe Nil
    }

    "unwrap what the transport failed with, and wait between attempts" in {
      val backend = FakeBackend.inOrder(Answer.Broken(java.net.ConnectException("refused")), Answer.Json(503, ""), Answer.hits(Dune))
      run(booksOf(backend, Retries).search.documents) should have size 1
    }

    "stream every page in order and release the scroll at the end" in {
      val (backend, _) = paging(3000)
      run(collect(booksOf(backend).search.batchSize(1).stream)) should have size 3000
      backend.requests.count(_.method == HttpMethod.Delete) shouldBe 1
      backend.requests.last.method shouldBe HttpMethod.Delete
    }

    "stop asking for pages once the reader has enough, and still release the scroll" in {
      val (backend, served) = paging(1000)
      run(take(booksOf(backend).search.batchSize(1).stream, 3)) should have size 3
      served.get should be <= 5
      eventually(backend.requests.last.method shouldBe HttpMethod.Delete)
    }

    "abort the request when its fiber is cancelled" in {
      val backend = FakeBackend.answering { case _ => Answer.Never }
      cancelOnce(booksOf(backend).search.documents)(backend.requests.nonEmpty)
      eventually(backend.cancelled.map(_.toString) shouldBe List("POST /books/_search"))
    }

    "release the scroll when a stream is cancelled while it waits for a page" in {
      val backend = FakeBackend.answering {
        case request if request.method == HttpMethod.Delete => Answer.ok("{}")
        case request if request.path.endsWith("/scroll")    => Answer.Never
        case _                                              => Answer.scrolled("s")(Dune)
      }
      cancelOnce(collect(booksOf(backend).search.batchSize(1).stream))(backend.requests.size == 2)
      eventually(backend.requests.map(_.toString) shouldBe List("POST /books/_search", "POST /_search/scroll", "DELETE /_search/scroll"))
    }

    "release the scroll whose first page arrives only after the stream was cancelled" in {
      val opening = CompletableFuture[HttpResponse]()
      val backend = OpeningBackend(opening)
      val books   = OpenSearchClient.fromBackend[F, S](FakeBackend.Settings, backend).index(Books)

      cancelOnce(collect(books.search.batchSize(1).stream))(backend.asked.getCount == 0)
      opening.isCancelled shouldBe false
      backend.closed.get shouldBe 0
      opening.complete(OpeningBackend.Page)
      eventually(backend.closed.get shouldBe 1)
    }

    "release the scroll exactly once when its first page and the cancellation come together" in {
      val closings = List.tabulate(300) { round =>
        val opening = CompletableFuture[HttpResponse]()
        val backend = OpeningBackend(opening)
        val books   = OpenSearchClient.fromBackend[F, S](FakeBackend.Settings, backend).index(Books)
        val server  = Thread { () =>
          backend.asked.await()
          opening.complete(OpeningBackend.Page): Unit
        }

        server.start()
        cancelOnce(collect(books.search.batchSize(1).stream)) {
          backend.asked.await()
          val until = System.nanoTime + (round % 100) * 2000L
          while System.nanoTime < until do Thread.onSpinWait()
          true
        }
        server.join()
        backend
      }

      eventually(closings.map(_.closed.get).distinct shouldBe List(1))
    }

    "release the scroll when the very first page cannot be used" in {
      val unfit   = Answer.scrolled("s")("""{"id":1}""")
      val partial = Answer.ok("""{"_scroll_id":"s","timed_out":true,"_shards":{"total":1,"successful":1,"failed":0},"hits":{"hits":[]}}""")

      List(unfit, partial).foreach { page =>
        val backend = FakeBackend.inOrder(page, Answer.ok("{}"))
        an[OpenSearchError] should be thrownBy run(collect(booksOf(backend).search.batchSize(1).stream))
        backend.requests.map(_.toString) shouldBe List("POST /books/_search", "DELETE /_search/scroll")
      }
    }

    "write a stream in bulks of the size asked for" in {
      val backend = FakeBackend.answering { case request =>
        val items = request.body.linesIterator.count(_.startsWith("""{"index":"""))
        Answer.ok(List.fill(items)("""{"index":{"_id":"1","result":"created","status":201}}""").mkString("""{"errors":false,"items":[""", ",", "]}"))
      }
      val many    = List.tabulate(7)(i => Book(i.toString, "x", i))
      run(booksOf(backend).saveStream(streamOf(many), chunkSize = 3)) shouldBe 7
      backend.requests.map(_.body.linesIterator.size) shouldBe List(6, 6, 2)
    }
  }

private final class OpeningBackend(opening: CompletableFuture[HttpResponse]) extends HttpBackend:
  val asked: CountDownLatch = CountDownLatch(1)
  val closed: AtomicInteger = AtomicInteger(0)

  def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]): CompletableFuture[HttpResponse] =
    if request.method == HttpMethod.Delete
    then
      closed.incrementAndGet(): Unit
      CompletableFuture.completedFuture(HttpResponse(200, "{}".getBytes))
    else if request.path.endsWith("/scroll")
    then CompletableFuture()
    else
      asked.countDown()
      opening
  end send

  def close(): Unit = ()

private object OpeningBackend:
  val Page: HttpResponse = HttpResponse(
    200,
    s"""{"_scroll_id":"s","took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"failed":0},"hits":{"hits":[{"_index":"books","_id":"1","_source":$Dune}]}}""".getBytes
  )
