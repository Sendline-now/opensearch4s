package opensearch4s.http

import java.net.URI
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.net.http.{HttpClient, HttpRequest as JdkRequest, HttpResponse as JdkResponse}
import java.util.concurrent.{CancellationException, CompletableFuture, ConcurrentHashMap, ConcurrentLinkedQueue, Executor, ForkJoinPool, TimeUnit, TimeoutException}

import scala.util.control.NonFatal

import opensearch4s.ClientSettings

import scala.jdk.CollectionConverters.given

private[opensearch4s] final class JdkHttpBackend(settings: ClientSettings) extends HttpBackend:
  private val pending: java.util.Set[JdkHttpBackend.Answer] = ConcurrentHashMap.newKeySet()

  private val turns = JdkHttpBackend.Turns(settings.maxConcurrentRequests)

  private val client: HttpClient =
    val builder = HttpClient.newBuilder
      .version(HttpClient.Version.HTTP_1_1)
      .followRedirects(HttpClient.Redirect.NEVER)
      .executor(JdkHttpBackend.Inline)
      .connectTimeout(Duration.ofNanos(math.max(1L, math.min(settings.connectTimeout.toNanos, settings.requestTimeout.toNanos / 2))))

    settings.sslContext.foreach(builder.sslContext)
    builder.build
  end client

  def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]): CompletableFuture[HttpResponse] =
    val publisher =
      if request.body.isEmpty
      then JdkRequest.BodyPublishers.noBody
      else JdkRequest.BodyPublishers.ofByteArray(request.body)

    val builder = JdkRequest
      .newBuilder(URI.create(s"$node${request.target}"))
      .method(request.method.name, publisher)

    if !request.body.isEmpty then builder.header("Content-Type", request.contentType): Unit
    headers.foreach(JdkHttpBackend.add(builder, _, _))

    val ready  = builder.build
    val answer = JdkHttpBackend.Answer(() => client.sendAsync(ready, JdkResponse.BodyHandlers.ofByteArray))
    pending.add(answer): Unit
    answer.whenComplete((_, _) => pending.remove(answer): Unit): Unit
    answer.orTimeout(request.timeout.getOrElse(settings.requestTimeout).toNanos, TimeUnit.NANOSECONDS): Unit
    turns.start(answer, request.isUrgent)
    answer
  end send

  def close(): Unit =
    turns.close()
    pending.forEach(_.cancel(true): Unit)
    client match
      case closeable: AutoCloseable => closeable.close()
      case _                        => ()

private[opensearch4s] object JdkHttpBackend:

  private val Inline: Executor = _.run()

  final class Answer(send: () => CompletableFuture[JdkResponse[Array[Byte]]]) extends CompletableFuture[HttpResponse]:

    def exchange(over: () => Unit): Unit =
      val exchange =
        try send()
        catch case NonFatal(error) => CompletableFuture.failedFuture(error)

      exchange.whenComplete { (response, error) =>
        over()
        if error == null
        then complete(HttpResponse(response.statusCode, response.body, headersOf(response))): Unit
        else completeExceptionally(error): Unit
      }: Unit

      whenComplete { (_, error) =>
        error match
          case _: (TimeoutException | CancellationException) => exchange.cancel(true): Unit
          case _                                             => ()
      }: Unit
    end exchange
  end Answer

  final class Turns(limit: Int):
    private val urgent  = ConcurrentLinkedQueue[Answer]()
    private val waiting = ConcurrentLinkedQueue[Answer]()
    private val taken   = AtomicInteger(0)
    private val rounds  = AtomicInteger(0)

    @volatile private var closed = false

    def start(answer: Answer, isUrgent: Boolean): Unit =
      if closed
      then answer.completeExceptionally(IllegalStateException("the client is closed")): Unit
      else
        (if isUrgent then urgent else waiting).add(answer): Unit
        proceed()

    def close(): Unit =
      closed = true
      urgent.clear()
      waiting.clear()

    private def proceed(): Unit =
      if rounds.getAndIncrement() == 0
      then
        var seen = 1
        while
          startWaiting()
          seen = rounds.addAndGet(-seen)
          seen > 0
        do ()
    end proceed

    private def startWaiting(): Unit =
      while !closed && taken.get < limit && !(urgent.isEmpty && waiting.isEmpty)
      do
        val next = Option(urgent.poll()).getOrElse(waiting.poll())

        if next != null && !next.isDone
        then
          taken.incrementAndGet(): Unit
          next.exchange(() =>
            taken.decrementAndGet(): Unit
            if !(urgent.isEmpty && waiting.isEmpty)
            then ForkJoinPool.commonPool.execute(() => proceed())
          )
    end startWaiting
  end Turns

  private def add(builder: JdkRequest.Builder, name: String, value: String): Unit =
    try builder.header(name, value): Unit
    catch
      case _: IllegalArgumentException =>
        throw IllegalArgumentException(
          s"the header '$name' cannot be sent: its name is reserved, or its value has a character that a header cannot hold, such as a newline"
        )

  private def headersOf(response: JdkResponse[?]): Vector[(String, String)] =
    response.headers.map.asScala.iterator.flatMap((name, values) => values.asScala.iterator.map(name -> _)).toVector
