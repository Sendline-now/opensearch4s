package opensearch4s.internal

import java.net.URI
import java.io.IOException
import java.net.ConnectException
import java.time.temporal.ChronoUnit
import java.time.{Instant, ZonedDateTime}
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLHandshakeException
import java.nio.channels.UnresolvedAddressException
import java.net.http.{HttpConnectTimeoutException, HttpTimeoutException}
import java.util.concurrent.{CompletableFuture, CompletionException, ExecutionException, TimeUnit, TimeoutException}

import scala.util.Try
import scala.annotation.tailrec
import scala.util.control.NonFatal
import scala.concurrent.duration.FiniteDuration

import opensearch4s.{ClientSettings, Effect, OpenSearchError}
import opensearch4s.http.{HttpBackend, HttpRequest, HttpResponse, Repeat}

private[opensearch4s] final class Dispatcher[F[*]](settings: ClientSettings, backend: HttpBackend)(using F: Effect[F]):
  private val pool = NodePool(settings.nodes, settings.nodeRest)

  def bulkLimits: BulkLimits = BulkLimits(settings.maxBulkBytes, settings.retryPolicy)

  def requestTimeout: FiniteDuration = settings.requestTimeout

  def send(request: HttpRequest): F[HttpResponse] = attempt(request, 1, 0)(identity)

  def sendToEnd(request: HttpRequest)(answered: HttpResponse => Unit): F[HttpResponse] =
    attempt(request, 1, 0) { exchange =>
      exchange.whenComplete((response, _) => if response != null then answered(response)).thenApply(identity)
    }

  def forget(request: HttpRequest): Unit =
    val node = settings.nodes(pool.next())

    try backend.send(node, request, headersOf(node, request)): Unit
    catch case NonFatal(_) => ()

  def close: F[Unit] = F.delay(backend.close())

  private def attempt(request: HttpRequest, number: Int, refusals: Int)(
      watched: CompletableFuture[HttpResponse] => CompletableFuture[HttpResponse]
  ): F[HttpResponse] =
    F.suspend {
      val index = pool.next()
      val node  = settings.nodes(index)

      val exchanged = F.attempt(F.fromCompletableFuture(watched(backend.send(node, request, headersOf(node, request)))))

      F.flatMap(exchanged) {
        case Right(response) =>
          pool.answered(index)
          if number < settings.retryPolicy.attempts && Dispatcher.isWorthRepeating(request, response.status)
          then settings.retryPolicy.delayAfter(number, Dispatcher.askedToWait(response)).fold(F.pure(response))(again(request, number, _)(watched))
          else F.pure(response)

        case Left(wrapped) =>
          Dispatcher.unwrapped(wrapped) match
            case error if Dispatcher.neverArrived(error) =>
              pool.failed(index)
              if refusals < settings.nodes.size - 1 && pool.hasRested then attempt(request, number, refusals + 1)(watched)
              else if number >= settings.retryPolicy.attempts then F.raiseError(unreachable(error))
              else again(request, number, settings.retryPolicy.delayAfter(number))(watched)

            case _: (HttpTimeoutException | TimeoutException) =>
              F.raiseError(OpenSearchError.Timeout(request.toString, request.timeout.getOrElse(settings.requestTimeout)))

            case error: IOException =>
              if request.repeat == Repeat.Always && number < settings.retryPolicy.attempts
              then again(request, number, settings.retryPolicy.delayAfter(number))(watched)
              else F.raiseError(OpenSearchError.ConnectionLost(request.toString, error))

            case error => F.raiseError(error)
      }
    }
  end attempt

  private def again(request: HttpRequest, number: Int, delay: FiniteDuration)(
      watched: CompletableFuture[HttpResponse] => CompletableFuture[HttpResponse]
  ): F[HttpResponse] =
    F.flatMap(F.sleep(delay))(_ => attempt(request, number + 1, 0)(watched))

  private def headersOf(node: URI, request: HttpRequest): Vector[(String, String)] =
    val added = settings.authentication.headers(node, request)
    request.headers.filterNot((name, _) => added.exists(_._1.equalsIgnoreCase(name))) ++ added

  private def unreachable(error: Throwable): OpenSearchError = OpenSearchError.Unreachable(settings.nodes.map(_.toString).toList, error)

private[opensearch4s] object Dispatcher:
  private val TooManyRequests = 429
  private val LongestWait     = 86400L
  private val Outage          = Set(502, 503, 504)

  private def isWorthRepeating(request: HttpRequest, status: Int): Boolean =
    request.repeat match
      case Repeat.Never       => false
      case Repeat.WhenRefused => status == TooManyRequests
      case Repeat.Always      => status == TooManyRequests || Outage(status)

  private def askedToWait(response: HttpResponse): Option[FiniteDuration] =
    response.header("Retry-After").map(_.trim).flatMap { text =>
      text.toLongOption.orElse(secondsUntil(text)).map(seconds => FiniteDuration(math.min(math.max(seconds, 0L), LongestWait), TimeUnit.SECONDS))
    }

  private def secondsUntil(date: String): Option[Long] =
    Try(ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME)).toOption.map(until => ChronoUnit.SECONDS.between(Instant.now, until) + 1)

  private def neverArrived(error: Throwable): Boolean =
    error match
      case _: (ConnectException | HttpConnectTimeoutException | UnresolvedAddressException | SSLHandshakeException) => true
      case _                                                                                                        => false

  @tailrec
  private def unwrapped(error: Throwable): Throwable =
    error match
      case wrapper: (CompletionException | ExecutionException) if wrapper.getCause != null => unwrapped(wrapper.getCause)
      case other                                                                           => other
