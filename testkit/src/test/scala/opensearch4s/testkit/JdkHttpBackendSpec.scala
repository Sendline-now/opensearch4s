package opensearch4s.testkit

import java.net.{InetAddress, ServerSocket, URI}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, ExecutionException, Executors, TimeUnit, TimeoutException}

import scala.util.Using
import scala.concurrent.duration.{DurationInt, DurationLong, FiniteDuration}

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import com.sun.net.httpserver.{HttpExchange, HttpServer}

import opensearch4s.json.RawJson
import opensearch4s.testkit.ProtocolSpec.Books
import opensearch4s.http.{Authentication, HttpBackend, HttpMethod, HttpRequest, RetryPolicy}
import opensearch4s.{ClientSettings, OpenSearchClient, OpenSearchError, OpenSearchIndex}

import opensearch4s.testkit.Sync.{bridge, effect}

import scala.jdk.CollectionConverters.given

object JdkHttpBackendSpec:
  private def loopback: InetAddress = InetAddress.getLoopbackAddress

  private def serving[A](answer: HttpExchange => Unit)(use: String => A): A =
    val server = HttpServer.create(java.net.InetSocketAddress(loopback, 0), 0)
    server.createContext("/", exchange => answer(exchange))
    server.start()
    try use(s"http://${loopback.getHostAddress}:${server.getAddress.getPort}")
    finally server.stop(0)

  final class Silent(halfOfAnAnswer: String = "") extends AutoCloseable:
    private val socket            = ServerSocket(0, 50, loopback)
    val connected: CountDownLatch = CountDownLatch(1)
    val hungUp: CountDownLatch    = CountDownLatch(1)

    private val reader = Thread { () =>
      try
        val connection = socket.accept()
        val in         = connection.getInputStream
        in.read(): Unit
        connected.countDown()
        connection.getOutputStream.write(halfOfAnAnswer.getBytes("UTF-8"))
        while in.read() >= 0 do ()
        hungUp.countDown()
      catch case _: java.io.IOException => if connected.getCount == 0 then hungUp.countDown()
    }

    reader.setDaemon(true)
    reader.start()

    def address: String = s"http://${loopback.getHostAddress}:${socket.getLocalPort}"

    def close(): Unit =
      socket.close()
      reader.interrupt()

final class JdkHttpBackendSpec extends AnyWordSpec, Matchers:
  import JdkHttpBackendSpec.*

  private def clientOf(settings: ClientSettings): OpenSearchClient[Sync, Sync.Listed] = OpenSearchClient[Sync, Sync.Listed](settings).unsafeRun()

  private def booksOf(settings: ClientSettings): OpenSearchIndex[Sync, Sync.Listed, ProtocolSpec.Book, String] = clientOf(settings).index(Books)

  "The HTTP backend" should {

    "send the method, the escaped target, the headers and the body, and hand back what came" in {
      val seen = AtomicReference(List.empty[String])

      serving { exchange =>
        val headers = exchange.getRequestHeaders
        seen.set(
          List(
            exchange.getRequestMethod,
            exchange.getRequestURI.toString,
            headers.get("Content-Type").asScala.mkString,
            headers.get("Authorization").asScala.mkString,
            new String(exchange.getRequestBody.readAllBytes, "UTF-8"),
          )
        )
        val body    = "ответ".getBytes("UTF-8")
        exchange.sendResponseHeaders(418, body.length.toLong)
        exchange.getResponseBody.write(body)
        exchange.close()
      } { address =>
        val request  = HttpRequest(HttpMethod.Post, "a b", "_search").withParam("q", "x&y").withBody(RawJson("""{"ü":1}"""))
        val response = clientOf(ClientSettings.of(address).withBasicAuth("user", "pass")).execute(request).unsafeRun()

        (response.status, response.text) shouldBe (418, "ответ")
        seen.get shouldBe List("POST", "/a%20b/_search?q=x%26y", "application/json", "Basic dXNlcjpwYXNz", """{"ü":1}""")
      }
    }

    "name a header it cannot send, and not its value" in {
      val settings = ClientSettings.of("http://127.0.0.1:1").withAuthentication(Authentication.bearer(() => "secret-token\n"))
      val failed   = the[IllegalArgumentException] thrownBy booksOf(settings).search.documents.unsafeRun()
      failed.getMessage should include("'Authorization'")
      failed.getMessage should not include "secret-token"
      failed.getCause shouldBe null
    }

    "go to another node when one refuses connections" in {
      serving { exchange =>
        exchange.sendResponseHeaders(200, -1)
        exchange.close()
      } { address =>
        val settings = ClientSettings.of("http://127.0.0.1:1", address).withRetryPolicy(RetryPolicy(attempts = 2, firstDelay = 1.milli, longestDelay = 1.milli))
        List.fill(4)(booksOf(settings).exists.unsafeRun()) shouldBe List.fill(4)(true)
      }
    }

    "fail with a Timeout after the time a request is given" in {
      Using.resource(Silent()) { server =>
        val failed = the[OpenSearchError.Timeout] thrownBy booksOf(ClientSettings.of(server.address)).withTimeout(200.millis).search.documents.unsafeRun()
        failed.after shouldBe 200.millis
      }
    }

    "fail with a Timeout, and hang up, when the answer stops halfway" in {
      Using.resource(Silent("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{\"took\":")) { server =>
        val started = System.nanoTime
        an[OpenSearchError.Timeout] should be thrownBy booksOf(ClientSettings.of(server.address)).withTimeout(300.millis).search.documents.unsafeRun()
        (System.nanoTime - started).nanos should be < 3.seconds
        server.hungUp.await(5, TimeUnit.SECONDS) shouldBe true
      }
    }

    "hang up when the request is cancelled" in {
      Using.resource(Silent()) { server =>
        val settings = ClientSettings.of(server.address)
        val backend  = HttpBackend.jdk(settings)
        val answer   = backend.send(URI.create(server.address), HttpRequest(HttpMethod.Get, "x"), Vector.empty)

        server.connected.await(5, TimeUnit.SECONDS) shouldBe true
        answer.cancel(true) shouldBe true
        server.hungUp.await(5, TimeUnit.SECONDS) shouldBe true
        backend.close()
      }
    }

    "have no more requests under way than it is allowed, and answer them all" in {
      val now     = AtomicInteger(0)
      val most    = AtomicInteger(0)
      val workers = Executors.newCachedThreadPool()

      serving { exchange =>
        workers.execute { () =>
          most.accumulateAndGet(now.incrementAndGet(), math.max): Unit
          Thread.sleep(5)
          now.decrementAndGet(): Unit
          exchange.sendResponseHeaders(200, -1)
          exchange.close()
        }
      } { address =>
        val backend = HttpBackend.jdk(ClientSettings.of(address).withMaxConcurrentRequests(4))
        val answers = List.fill(200)(backend.send(URI.create(address), HttpRequest(HttpMethod.Get, "x"), Vector.empty))
        answers.map(_.get(20, TimeUnit.SECONDS).status).toSet shouldBe Set(200)
        most.get should be <= 4
        most.get should be > 1
        backend.close()
      }
      workers.shutdown()
    }

    "let the next request go when one before it is cancelled or out of time, and forget those that gave up waiting" in {
      Using.resource(Silent()) { server =>
        val settings = ClientSettings.of(server.address).withMaxConcurrentRequests(1)
        val backend  = HttpBackend.jdk(settings)

        def send(address: String, timeout: FiniteDuration = 30.seconds) =
          backend.send(URI.create(address), HttpRequest(HttpMethod.Get, "x").withTimeout(Some(timeout)), Vector.empty)

        val stuck = send(server.address)
        server.connected.await(5, TimeUnit.SECONDS) shouldBe true
        val late  = send(server.address, 100.millis)
        intercept[ExecutionException](late.get(5, TimeUnit.SECONDS)).getCause shouldBe a[TimeoutException]

        val next = send("http://127.0.0.1:1")
        next.isDone shouldBe false
        stuck.cancel(true) shouldBe true
        intercept[ExecutionException](next.get(5, TimeUnit.SECONDS)).getCause shouldBe a[java.io.IOException]

        backend.close()
        an[Exception] should be thrownBy send(server.address).get(5, TimeUnit.SECONDS)
      }
    }

    "close a scroll before the requests that were already waiting for their turn" in {
      val first = CountDownLatch(1)
      val seen  = ConcurrentLinkedQueue[String]()

      serving { exchange =>
        seen.add(exchange.getRequestURI.getPath): Unit
        if exchange.getRequestURI.getPath == "/first" then first.await(10, TimeUnit.SECONDS): Unit
        exchange.sendResponseHeaders(200, -1)
        exchange.close()
      } { address =>
        val backend = HttpBackend.jdk(ClientSettings.of(address).withMaxConcurrentRequests(1))

        def send(request: HttpRequest) = backend.send(URI.create(address), request, Vector.empty)

        val before  = List("first", "second", "third").map(path => send(HttpRequest(HttpMethod.Get, path)))
        val closing = send(HttpRequest(HttpMethod.Delete, "_search", "scroll").urgent)

        first.countDown()
        (closing :: before).foreach(_.get(10, TimeUnit.SECONDS).status shouldBe 200)
        seen.asScala.toList shouldBe List("/first", "/_search/scroll", "/second", "/third")
        backend.close()
      }
    }

    "close at once, without waiting for an answer that may never come" in {
      Using.resource(Silent()) { server =>
        val backend = HttpBackend.jdk(ClientSettings.of(server.address))
        val answer  = backend.send(URI.create(server.address), HttpRequest(HttpMethod.Get, "x"), Vector.empty)
        server.connected.await(5, TimeUnit.SECONDS) shouldBe true

        val started = System.nanoTime
        backend.close()
        (System.nanoTime - started).nanos should be < 5.seconds
        an[Exception] should be thrownBy answer.get(5, TimeUnit.SECONDS)
      }
    }
  }
